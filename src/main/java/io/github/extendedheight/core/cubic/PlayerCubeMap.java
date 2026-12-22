package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.Packet;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MathHelper;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.ChunkWatchEvent;

import io.github.extendedheight.core.EhConfig;
import io.github.extendedheight.core.ICubicPlayer;
import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.core.gen.ViewOrder;
import io.github.extendedheight.net.SPacketColumnUnload;
import io.github.extendedheight.net.SPacketCubeBlocks;
import io.github.extendedheight.net.SPacketCubeUnload;
import io.github.extendedheight.net.SPacketCubes;
import io.github.extendedheight.net.SPacketCubicColumn;

/** C5: кто что видит (проект, 7.2) — колонки, кубы по взгляду с бюджетом, выгрузка, изменения блоков и света */
public final class PlayerCubeMap {

    /** Больше изменений в кубе — куб уходит заново целиком */
    private static final int MAX_CHANGES = SPacketCubeBlocks.MAX_CHANGES;
    /** Кубов в пакете выгрузки */
    private static final int UNLOAD_BATCH = 4096;

    private final CubicWorld w;
    private final Map<EntityPlayerMP, Viewer> viewers = new IdentityHashMap<>();
    private final Map<CubePos, Changes> changes = new HashMap<>();
    private final SPacketCubes.Builder builder = new SPacketCubes.Builder();
    private final List<Packet> tilePackets = new ArrayList<>();
    private int ticks;
    // Кандидаты на отправку: куб, его отправленная колонка, ключ сортировки (оценка << 32 | номер)
    private Cube[] candCube = new Cube[1024];
    private Sent[] candSent = new Sent[1024];
    private long[] candKey = new long[1024];

    // ---- счётчики ----
    public long cubesSent, cubesResent, bytesSent, columnsSent, topsSent, cubesUnloaded, columnsUnloaded, changePackets,
        changeResends, lightResends, scans, sendNanos;
    /** C7: тиков, когда отправка ждала клиента; подтверждений; наибольшее в пути; пустых кубов без массивов */
    public long throttledTicks, acks, maxInFlight, airCompacted;

    PlayerCubeMap(CubicWorld w) {
        this.w = w;
    }

    /** Отправленная игроку колонка: её кубы и пометки «отправить заново» */
    static final class Sent {

        final int cx, cz;
        /** Верх неба, отправленный последним (сравнение по ссылке: массив неизменяем) */
        int[] tops;
        int[] cys = new int[8];
        boolean[] stale = new boolean[8];
        int n;

        Sent(int cx, int cz) {
            this.cx = cx;
            this.cz = cz;
        }

        int indexOf(int cy) {
            for (int i = 0; i < n; i++) {
                if (cys[i] == cy) {
                    return i;
                }
            }
            return -1;
        }

        void add(int cy) {
            int i = indexOf(cy);
            if (i >= 0) {
                stale[i] = false;
                return;
            }
            if (n == cys.length) {
                cys = Arrays.copyOf(cys, n * 2);
                stale = Arrays.copyOf(stale, n * 2);
            }
            cys[n] = cy;
            stale[n] = false;
            n++;
        }

        void removeAt(int i) {
            n--;
            cys[i] = cys[n];
            stale[i] = stale[n];
        }
    }

    /** Игрок: отправленные колонки и кубы, прошлое положение и счётчики мира на прошлом обходе */
    static final class Viewer {

        final EntityPlayerMP player;
        final HashMap<Long, Sent> columns = new HashMap<>();
        int pcx = Integer.MIN_VALUE, pcy, pcz, h, v;
        /** C6: коробка с слоями впереди: x0, x1, y0, y1, z0, z1 */
        int bx0, bx1, by0, by1, bz0, bz1;
        long seenInsertions = -1, seenPopulates = -1;
        /** C7: обход отложен — клиент не подтвердил прошлые кубы */
        boolean throttled;
        int staleCount;
        /** Прошлый обход упёрся в бюджет */
        boolean more;
        /** C7: байт кубов в пути к клиенту (отправлено минус подтверждено) */
        long inFlight;

        Viewer(EntityPlayerMP player) {
            this.player = player;
        }
    }

    /** Изменения блоков куба за тик */
    static final class Changes {

        final int cx, cy, cz;
        short[] pos = new short[16];
        int n;

        Changes(int cx, int cy, int cz) {
            this.cx = cx;
            this.cy = cy;
            this.cz = cz;
        }
    }

    /** C7: ключ колонки с перемешанными битами (хеш Long от chunkXZ2Int — x ^ z, много совпадений) */
    static long colKey(int cx, int cz) {
        return ChunkCoordIntPair.chunkXZ2Int(cx, cz) * 0x9E3779B97F4A7C15L;
    }

    /** Вертикальная дальность игрока: ключ конфига (или H), не больше дальности клиента */
    static int verticalFor(EntityPlayerMP p, int h) {
        int v = EhConfig.cubicVertical(h);
        int client = p instanceof ICubicPlayer ? ((ICubicPlayer) p).eh$clientViewDistance() : 0;
        return client > 0 ? Math.max(1, Math.min(v, client)) : v;
    }

    /** C6: слоёв впереди по движению: край окна рендера клиента собирается сразу, со всеми соседями */
    static final int LEAD = 2;
    /** Порог скорости по оси, блоков за тик */
    private static final double LEAD_SPEED = 0.1;

    /** Быстрее этого (блоков за тик) — вдвое больше слоёв впереди: примерно полсекунды пути */
    private static final double FAST_SPEED = 2.0;

    /** Слоёв впереди в сторону уменьшения координаты */
    static int leadLo(double v) {
        return v < -LEAD_SPEED ? (v < -FAST_SPEED ? 2 * LEAD : LEAD) : 0;
    }

    /** Слоёв впереди в сторону увеличения координаты */
    static int leadHi(double v) {
        return v > LEAD_SPEED ? (v > FAST_SPEED ? 2 * LEAD : LEAD) : 0;
    }

    /** Коробка задевает окно 0…15 (с запасом) */
    static boolean touchesWindow(int pcy, int v) {
        return pcy - v <= 15 && pcy + v >= 0;
    }

    /** Стенд: кубы около игрока (по осям до r, по высоте dy0…dy1), которых у него нет */
    public int unsentNear(EntityPlayerMP p, int r, int dy0, int dy1) {
        Viewer vw = viewers.get(p);
        int pcx = MathHelper.floor_double(p.posX) >> 4;
        int pcy = MathHelper.floor_double(p.posY) >> 4;
        int pcz = MathHelper.floor_double(p.posZ) >> 4;
        int n = 0;
        for (int cx = pcx - r; cx <= pcx + r; cx++) {
            for (int cz = pcz - r; cz <= pcz + r; cz++) {
                Sent s = vw == null ? null : vw.columns.get(colKey(cx, cz));
                for (int cy = pcy + dy0; cy <= pcy + dy1; cy++) {
                    if (w.isValidCubeY(cy) && (s == null || s.indexOf(cy) < 0)) {
                        n++;
                    }
                }
            }
        }
        return n;
    }

    /** Стенд: байт кубов в пути к игроку */
    public long inFlight(EntityPlayerMP p) {
        Viewer vw = viewers.get(p);
        return vw == null ? 0 : vw.inFlight;
    }

    // ---- тик ----

    /** Конец тика кубов: выгрузка дальнего, колонки, затем кубы по взгляду в пределах бюджета */
    void tick(int h) {
        ticks++;
        List<EntityPlayer> players = w.viewPlayers();
        Iterator<Map.Entry<EntityPlayerMP, Viewer>> it = viewers.entrySet()
            .iterator();
        while (it.hasNext()) {
            EntityPlayerMP p = it.next()
                .getKey();
            // Учёт сбрасывается, только когда игрок ушёл из мира: иначе всё ушло бы заново
            if (!players.contains(p)) {
                it.remove();
            }
        }
        if (players.isEmpty()) {
            return;
        }
        long t0 = System.nanoTime();
        for (Object o : players) {
            if (!(o instanceof EntityPlayerMP)) {
                continue;
            }
            EntityPlayerMP p = (EntityPlayerMP) o;
            if (p.isDead) {
                // Мёртвому ничего не шлётся, но его учёт живёт до возрождения
                continue;
            }
            Viewer vw = viewers.get(p);
            if (vw == null) {
                vw = new Viewer(p);
                viewers.put(p, vw);
            }
            update(vw, h);
        }
        sendNanos += System.nanoTime() - t0;
    }

    private void update(Viewer vw, int h) {
        EntityPlayerMP p = vw.player;
        int v = verticalFor(p, h);
        int pcx = MathHelper.floor_double(p.posX) >> 4;
        int pcy = MathHelper.floor_double(p.posY) >> 4;
        int pcz = MathHelper.floor_double(p.posZ) >> 4;
        double[] m = w.motionOf(p);
        int bx0 = pcx - h - leadLo(m[0]), bx1 = pcx + h + leadHi(m[0]);
        int by0 = pcy - v - leadLo(m[1]), by1 = pcy + v + leadHi(m[1]);
        int bz0 = pcz - h - leadLo(m[2]), bz1 = pcz + h + leadHi(m[2]);
        boolean moved = pcx != vw.pcx || pcy != vw.pcy
            || pcz != vw.pcz
            || h != vw.h
            || v != vw.v
            || bx0 != vw.bx0
            || bx1 != vw.bx1
            || by0 != vw.by0
            || by1 != vw.by1
            || bz0 != vw.bz0
            || bz1 != vw.bz1;
        vw.bx0 = bx0;
        vw.bx1 = bx1;
        vw.by0 = by0;
        vw.by1 = by1;
        vw.bz0 = bz0;
        vw.bz1 = bz1;
        vw.pcx = pcx;
        vw.pcy = pcy;
        vw.pcz = pcz;
        vw.h = h;
        vw.v = v;
        if (moved || ticks % 20 == 0) {
            unloadFar(vw);
        }
        boolean newColumns = sendColumns(vw);
        if (moved || newColumns
            || vw.more
            || vw.throttled
            || vw.staleCount > 0
            || vw.seenInsertions != w.insertions
            || vw.seenPopulates != w.windowPopulates) {
            vw.seenInsertions = w.insertions;
            vw.seenPopulates = w.windowPopulates;
            sendCubes(vw);
        }
    }

    /** Колонки дальше H + 1 и кубы дальше V + 1 — явная выгрузка у клиента */
    private void unloadFar(Viewer vw) {
        int[] coords = null;
        int count = 0;
        boolean window = touchesWindow(vw.pcy, vw.v + 1);
        Iterator<Sent> it = vw.columns.values()
            .iterator();
        while (it.hasNext()) {
            Sent s = it.next();
            if (s.cx < vw.bx0 - 1 || s.cx > vw.bx1 + 1 || s.cz < vw.bz0 - 1 || s.cz > vw.bz1 + 1) {
                for (int i = 0; i < s.n; i++) {
                    if (s.stale[i]) {
                        vw.staleCount--;
                    }
                }
                send(vw, new SPacketColumnUnload(s.cx, s.cz));
                columnsUnloaded++;
                it.remove();
                continue;
            }
            for (int i = s.n - 1; i >= 0; i--) {
                int cy = s.cys[i];
                if (cy >= vw.by0 - 1 && cy <= vw.by1 + 1 || window && cy >= 0 && cy < 16) {
                    continue;
                }
                if (coords == null) {
                    coords = new int[UNLOAD_BATCH * 3];
                }
                coords[count * 3] = s.cx;
                coords[count * 3 + 1] = cy;
                coords[count * 3 + 2] = s.cz;
                if (s.stale[i]) {
                    vw.staleCount--;
                }
                s.removeAt(i);
                cubesUnloaded++;
                if (++count == UNLOAD_BATCH) {
                    send(vw, new SPacketCubeUnload(coords, count));
                    count = 0;
                }
            }
        }
        if (count > 0) {
            send(vw, new SPacketCubeUnload(coords, count));
        }
        if (vw.staleCount < 0) {
            vw.staleCount = 0;
        }
    }

    /** Колонки квадрата H, загруженные на сервере: новые — целиком, сменился верх неба — только верх */
    private boolean sendColumns(Viewer vw) {
        boolean added = false;
        for (int cx = vw.bx0; cx <= vw.bx1; cx++) {
            for (int cz = vw.bz0; cz <= vw.bz1; cz++) {
                CubicColumn col = w.peekColumn(cx, cz);
                if (col == null) {
                    continue;
                }
                long key = colKey(cx, cz);
                Sent s = vw.columns.get(key);
                int[] tops = col.skyTops();
                if (s == null) {
                    s = new Sent(cx, cz);
                    s.tops = tops;
                    vw.columns.put(key, s);
                    send(vw, new SPacketCubicColumn(cx, cz, SectionBlocks.biomes(col.chunk), tops));
                    MinecraftForge.EVENT_BUS.post(new ChunkWatchEvent.Watch(new ChunkCoordIntPair(cx, cz), vw.player));
                    columnsSent++;
                    added = true;
                } else if (s.tops != tops) {
                    s.tops = tops;
                    send(vw, new SPacketCubicColumn(cx, cz, null, tops));
                    topsSent++;
                }
            }
        }
        return added;
    }

    /** Кубы коробки, которых у игрока нет или которые устарели: по взгляду, в пределах бюджета */
    private void sendCubes(Viewer vw) {
        long cap = inFlightCap();
        vw.throttled = vw.inFlight >= cap;
        if (vw.throttled) {
            // Клиент не успевает: не копим пакеты у него, ждём подтверждений
            throttledTicks++;
            return;
        }
        scans++;
        EntityPlayerMP p = vw.player;
        double[] m = w.motionOf(p);
        double[] dir = ViewOrder.direction3d(p, m[0], m[1], m[2]);
        boolean window = touchesWindow(vw.pcy, vw.v);
        int n = 0;
        for (int cx = vw.bx0; cx <= vw.bx1; cx++) {
            for (int cz = vw.bz0; cz <= vw.bz1; cz++) {
                Sent s = vw.columns.get(colKey(cx, cz));
                if (s == null) {
                    continue;
                }
                CubicColumn col = w.peekColumn(cx, cz);
                if (col == null || col.cubeCount() == 0) {
                    continue;
                }
                int lo = vw.by0, hi = vw.by1;
                for (int pass = 0; pass < 2; pass++) {
                    int from = pass == 0 ? lo : 0, to = pass == 0 ? hi : 15;
                    if (pass == 1 && !window) {
                        break;
                    }
                    for (int cy = from; cy <= to; cy++) {
                        if (pass == 1 && cy >= lo && cy <= hi || !w.isValidCubeY(cy)) {
                            continue;
                        }
                        Cube c = col.get(cy);
                        if (c == null || cy >= 0 && cy < 16 && !col.chunk.isTerrainPopulated) {
                            continue;
                        }
                        int i = s.indexOf(cy);
                        if (i >= 0 && !s.stale[i]) {
                            continue;
                        }
                        double score = ViewOrder.score3d(p.posX, p.posY, p.posZ, dir[0], dir[1], dir[2], cx, cy, cz);
                        if (n == candCube.length) {
                            candCube = Arrays.copyOf(candCube, n * 2);
                            candSent = Arrays.copyOf(candSent, n * 2);
                            candKey = Arrays.copyOf(candKey, n * 2);
                        }
                        candCube[n] = c;
                        candSent[n] = s;
                        candKey[n] = (long) Float.floatToIntBits((float) score) << 32 | n;
                        n++;
                    }
                }
            }
        }
        Arrays.sort(candKey, 0, n);
        long budget = EhConfig.cubicSendBudgetKb * 1024L;
        long used = 0;
        int sent = 0;
        for (int k = 0; k < n; k++) {
            int i = (int) candKey[k];
            Cube c = candCube[i];
            ExtendedBlockStorage ebs = c.storage();
            if (ebs != null && isOpenAir(c, ebs)) {
                // Пустой куб под открытым небом клиент светит сам: без массивов
                ebs = null;
                airCompacted++;
            }
            int bytes = SPacketCubes.cubeBytes(ebs);
            if (sent > 0 && (used + bytes > budget || vw.inFlight + used + bytes > cap)) {
                break;
            }
            Sent s = candSent[i];
            int at = s.indexOf(c.cy);
            if (at >= 0) {
                if (s.stale[at]) {
                    vw.staleCount--;
                }
                cubesResent++;
            }
            s.add(c.cy);
            builder.add(c.cx, c.cy, c.cz, ebs);
            used += bytes;
            sent++;
            collectTiles(c);
            if (builder.isFull()) {
                sendCubesPacket(vw, builder.build());
            }
        }
        sendCubesPacket(vw, builder.build());
        for (Packet tp : tilePackets) {
            send(vw, tp);
        }
        tilePackets.clear();
        SafeFill.fill(candCube, 0, n, null);
        SafeFill.fill(candSent, 0, n, null);
        if (vw.staleCount < 0) {
            vw.staleCount = 0;
        }
        vw.more = sent < n;
        cubesSent += sent;
        bytesSent += used;
    }

    /** C7: предел байт в пути к одному клиенту — 8 бюджетов тика, не меньше 4 МиБ */
    static long inFlightCap() {
        return Math.max(4L << 20, 8L * EhConfig.cubicSendBudgetKb * 1024L);
    }

    /** Пакет кубов: его байты в пути, пока клиент не подтвердит */
    private void sendCubesPacket(Viewer vw, SPacketCubes p) {
        if (p == null) {
            return;
        }
        if (vw.player.playerNetServerHandler != null) {
            // Без сети (игрок стенда) пакет никуда не уходит и подтверждения не будет
            vw.inFlight += p.raw.length;
            maxInFlight = Math.max(maxInFlight, vw.inFlight);
        }
        send(vw, p);
    }

    /** C7: клиент обработал пакет кубов */
    void ack(EntityPlayerMP p, int bytes) {
        Viewer vw = viewers.get(p);
        if (vw != null) {
            vw.inFlight = Math.max(0, vw.inFlight - bytes);
        }
        acks++;
    }

    /** Пустой куб без света блоков, в небе 15 выше верха колонки: клиент посветит его сам */
    private boolean isOpenAir(Cube c, ExtendedBlockStorage ebs) {
        if (!ebs.isEmpty() || ebs.getSkylightArray() == null) {
            return false;
        }
        CubicColumn col = w.peekColumn(c.cx, c.cz);
        if (col == null) {
            return false;
        }
        int[] tops = col.skyTops();
        if (tops == null) {
            return false;
        }
        for (int t : tops) {
            if (t != CubicLight.NONE && t >= c.cy) {
                return false;
            }
        }
        for (byte b : ebs.getBlocklightArray().data) {
            if (b != 0) {
                return false;
            }
        }
        for (byte b : ebs.getSkylightArray().data) {
            if (b != (byte) 0xFF) {
                return false;
            }
        }
        return true;
    }

    /** Пакеты описания тайлов куба: после данных куба */
    private void collectTiles(Cube c) {
        CubicColumn col = w.peekColumn(c.cx, c.cz);
        if (col == null || col.chunk.chunkTileEntityMap.isEmpty()) {
            return;
        }
        for (Object o : col.chunk.chunkTileEntityMap.values()) {
            TileEntity te = (TileEntity) o;
            if (te.yCoord >> 4 == c.cy && !te.isInvalid()) {
                Packet d = te.getDescriptionPacket();
                if (d != null) {
                    tilePackets.add(d);
                }
            }
        }
    }

    private static void send(Viewer vw, Packet packet) {
        if (packet != null && vw.player.playerNetServerHandler != null) {
            vw.player.playerNetServerHandler.sendPacket(packet);
        }
    }

    // ---- изменения ----

    /** Пересвет изменил свет куба: тем, у кого он есть, — заново целиком */
    void cubeChanged(Cube cube) {
        if (viewers.isEmpty()) {
            return;
        }
        long key = colKey(cube.cx, cube.cz);
        for (Viewer vw : viewers.values()) {
            Sent s = vw.columns.get(key);
            int i = s == null ? -1 : s.indexOf(cube.cy);
            if (i >= 0 && !s.stale[i]) {
                s.stale[i] = true;
                vw.staleCount++;
                lightResends++;
            }
        }
    }

    /** PlayerManager.markBlockForUpdate: позиция в изменения куба */
    void markBlock(int x, int y, int z) {
        if (viewers.isEmpty() || !w.isValidCubeY(y >> 4)) {
            return;
        }
        CubePos key = new CubePos(x >> 4, y >> 4, z >> 4);
        Changes ch = changes.get(key);
        if (ch == null) {
            ch = new Changes(x >> 4, y >> 4, z >> 4);
            changes.put(key, ch);
        }
        if (ch.n > MAX_CHANGES) {
            return;
        }
        short pos = (short) ((y & 15) << 8 | (z & 15) << 4 | x & 15);
        for (int i = 0; i < ch.n; i++) {
            if (ch.pos[i] == pos) {
                return;
            }
        }
        if (ch.n == ch.pos.length) {
            ch.pos = Arrays.copyOf(ch.pos, ch.n * 2);
        }
        ch.pos[ch.n++] = pos;
    }

    /** Изменения за тик: до 64 — пакетом изменений, больше — куб заново; только игрокам, у кого куб есть */
    void flushChanges() {
        if (changes.isEmpty()) {
            return;
        }
        for (Changes ch : changes.values()) {
            Cube cube = w.peekCube(ch.cx, ch.cy, ch.cz);
            if (cube == null) {
                continue;
            }
            long key = colKey(ch.cx, ch.cz);
            SPacketCubeBlocks packet = null;
            for (Viewer vw : viewers.values()) {
                Sent s = vw.columns.get(key);
                int i = s == null ? -1 : s.indexOf(ch.cy);
                if (i < 0 || s.stale[i]) {
                    continue;
                }
                if (ch.n > MAX_CHANGES) {
                    s.stale[i] = true;
                    vw.staleCount++;
                    changeResends++;
                    continue;
                }
                if (packet == null) {
                    packet = new SPacketCubeBlocks(ch.cx, ch.cy, ch.cz, ch.pos, ch.n, cube.storage());
                }
                send(vw, packet);
                changePackets++;
                for (int k = 0; k < ch.n; k++) {
                    int pos = ch.pos[k];
                    int x = (ch.cx << 4) + (pos & 15), y = (ch.cy << 4) + (pos >> 8 & 15),
                        z = (ch.cz << 4) + (pos >> 4 & 15);
                    TileEntity te = w.world.getTileEntity(x, y, z);
                    if (te != null) {
                        Packet d = te.getDescriptionPacket();
                        if (d != null) {
                            send(vw, d);
                        }
                    }
                }
            }
        }
        changes.clear();
    }

    // ---- сводка ----

    /** Кубов, отправленных игрокам и ещё не выгруженных у них */
    public int cubesAtClients() {
        int n = 0;
        for (Viewer vw : viewers.values()) {
            for (Sent s : vw.columns.values()) {
                n += s.n;
            }
        }
        return n;
    }

    public String stats() {
        return "sent " + cubesSent
            + " (resent "
            + cubesResent
            + ", light "
            + lightResends
            + ", blocks "
            + changeResends
            + "), MB "
            + (bytesSent >> 20)
            + ", columns "
            + columnsSent
            + " (tops "
            + topsSent
            + "), unloaded "
            + cubesUnloaded
            + " cubes / "
            + columnsUnloaded
            + " columns, change packets "
            + changePackets
            + ", scans "
            + scans
            + ", throttled "
            + throttledTicks
            + ", acks "
            + acks
            + ", max in flight KB "
            + (maxInFlight >> 10)
            + ", open air "
            + airCompacted
            + String.format(java.util.Locale.ROOT, ", %.1f ms", sendNanos / 1e6);
    }
}

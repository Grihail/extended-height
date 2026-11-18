package io.github.extendedheight.core.gen;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.gen.IParallelTerrain;
import io.github.extendedheight.core.EhConfig;

/** G2: генерация чанков впереди игроков в свободное время тика; порядок вызовов ванильный, меняется только момент */
public final class PregenScheduler {

    private static final long TICK_NANOS = 50_000_000L;
    /** Запас до конца тика, чтобы не выйти за 50 мс */
    private static final long MARGIN_NANOS = 3_000_000L;
    /** Пересчёт списка кандидатов игрока не чаще, чем раз в столько тиков */
    private static final int REPLAN_TICKS = 10;
    /** Столько первых кандидатов плана ставится в пул сразу */
    private static final int PREFETCH_AHEAD = 96;

    private static PregenScheduler instance;

    /** Состояние игрока: сглаженная скорость и очередь кандидатов */
    private static final class PlayerState {

        double lastX, lastZ, velX, velZ;
        boolean hasLast;
        int planTick;
        int planChunkX = Integer.MIN_VALUE, planChunkZ = Integer.MIN_VALUE;
        /** Направление на момент плана */
        double planDirX, planDirZ;
        final List<long[]> queue = new ArrayList<>();
    }

    private final Map<EntityPlayerMP, PlayerState> players = new HashMap<>();
    /** Подготовленные чанки по измерению: их не видит ни один игрок, выгружаем сами */
    private final Map<Integer, Set<Long>> prepared = new HashMap<>();
    private long tickStart;
    private int tick;
    /** Скользящее среднее стоимости одного чанка, нс */
    private double chunkNanos = 5_000_000;
    private long generatedTotal;
    /** Тиков с нехваткой памяти (для стенда) */
    private long pressureTicks;
    private long spentNanos;
    /** Время генерации заранее в последнем тике, нс (для стенда) */
    private long lastTickNanos;

    private PregenScheduler() {}

    /** Вызывается при старте сервера: включает G2 по конфигу */
    public static void serverStarting() {
        if (!EhConfig.pregenAhead || instance != null) {
            return;
        }
        if (hodgepodgeThrottle()) {
            ExtendedHeightMod.LOG.info(
                "generation.pregenAhead is on, but Hodgepodge throttleChunkGeneration is on too: two chunk generation "
                    + "schedulers must not run together, so generating ahead is off");
            return;
        }
        instance = new PregenScheduler();
        FMLCommonHandler.instance()
            .bus()
            .register(instance);
        ExtendedHeightMod.LOG.info(
            "Generating chunks ahead of players in extended dimensions: ring {}, lookahead {} s, budget {} ms per tick, "
                + "up to {} prepared",
            EhConfig.pregenRadius,
            EhConfig.pregenLookaheadSeconds,
            EhConfig.tickBudgetMs,
            EhConfig.maxPreparedChunks);
    }

    public static void serverStopped() {
        TerrainPool.shutdown();
        if (instance != null) {
            FMLCommonHandler.instance()
                .bus()
                .unregister(instance);
            instance = null;
        }
    }

    /** Тиков с нехваткой памяти с запуска (для стенда) */
    public static long pressureTicks() {
        return instance == null ? 0 : instance.pressureTicks;
    }

    /** Сколько чанков сгенерировано заранее с запуска (для стенда) */
    public static long generated() {
        return instance == null ? 0 : instance.generatedTotal;
    }

    /** Оценка стоимости одного чанка (мс) и всё время генерации заранее (мс) — для стенда */
    public static double[] costs() {
        return instance == null ? new double[2] : new double[] { instance.chunkNanos / 1e6, instance.spentNanos / 1e6 };
    }

    /** Время генерации заранее в последнем тике, мс */
    public static double lastTickMs() {
        return instance == null ? 0 : instance.lastTickNanos / 1e6;
    }

    public static boolean active() {
        return instance != null;
    }

    @SubscribeEvent
    public void onTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            tickStart = System.nanoTime();
            return;
        }
        tick++;
        long before = spentNanos;
        onTickEnd();
        lastTickNanos = spentNanos - before;
    }

    private void onTickEnd() {
        MinecraftServer server = MinecraftServer.getServer();
        long now = System.nanoTime();
        long budget = Math.min(EhConfig.tickBudgetMs * 1_000_000L, TICK_NANOS - (now - tickStart) - MARGIN_NANOS);
        long deadline = now + budget;
        int view = server.getConfigurationManager()
            .getViewDistance();
        players.keySet()
            .retainAll(server.getConfigurationManager().playerEntityList);
        updateFocus(server);
        boolean pressure = GenBudget.pressure();
        if (pressure) {
            pressureTicks++;
        }
        for (WorldServer world : server.worldServers) {
            // Только расширенные измерения: ванильные миры работают на ванильном коде (решение В8)
            if (world.playerEntities.isEmpty() || !ExtendedHeight.isExtended(world)) {
                continue;
            }
            for (Object o : world.playerEntities) {
                EntityPlayerMP player = (EntityPlayerMP) o;
                PlayerState st = players.computeIfAbsent(player, p -> new PlayerState());
                track(player, st);
                // Память на исходе: заранее ничего не генерируем, иначе сборщик мусора встанет
                if (budget > 0 && !pressure) {
                    plan(world, player, st, view);
                    deadline = generate(world, st, deadline);
                }
            }
        }
        if (tick % 20 == 0) {
            cleanup(server, view, pressure);
        }
    }

    /** Колонки игроков расширенных измерений для приоритета задач пула: ближние к игроку считаются первыми */
    private static void updateFocus(MinecraftServer server) {
        List<Integer> cols = new ArrayList<>();
        List<double[]> view = new ArrayList<>();
        for (WorldServer world : server.worldServers) {
            if (!ExtendedHeight.isExtended(world)) {
                continue;
            }
            for (Object o : world.playerEntities) {
                EntityPlayerMP p = (EntityPlayerMP) o;
                cols.add((int) Math.floor(p.posX) >> 4);
                cols.add((int) Math.floor(p.posZ) >> 4);
                double[] d = ViewOrder.direction(p);
                view.add(new double[] { p.posX, p.posZ, d[0], d[1] });
            }
        }
        int[] f = new int[cols.size()];
        for (int i = 0; i < f.length; i++) {
            f[i] = cols.get(i);
        }
        double[] v = new double[view.size() * 4];
        for (int i = 0; i < view.size(); i++) {
            System.arraycopy(view.get(i), 0, v, i * 4, 4);
        }
        TerrainPool.setFocus(f);
        TerrainPool.setView(v);
    }

    /** Сглаженная скорость игрока, блоков за тик */
    private static void track(EntityPlayerMP player, PlayerState st) {
        if (st.hasLast) {
            st.velX = 0.7 * st.velX + 0.3 * (player.posX - st.lastX);
            st.velZ = 0.7 * st.velZ + 0.3 * (player.posZ - st.lastZ);
        }
        st.lastX = player.posX;
        st.lastZ = player.posZ;
        st.hasLast = true;
    }

    /** Кандидаты: чанки в радиусе view + кольцо у текущего и упреждённого положения, ближние к игроку первыми */
    private void plan(WorldServer world, EntityPlayerMP player, PlayerState st, int view) {
        int pcx = (int) Math.floor(player.posX) >> 4, pcz = (int) Math.floor(player.posZ) >> 4;
        // Направление взгляда и движения: впереди — первыми; поворот больше ~30° — план заново
        double[] dir = EhConfig.viewFirst ? ViewOrder.direction(player) : new double[2];
        double tx = dir[0] - st.planDirX, tz = dir[1] - st.planDirZ;
        if (tick - st.planTick < REPLAN_TICKS && pcx == st.planChunkX
            && pcz == st.planChunkZ
            && tx * tx + tz * tz < 0.25
            && !st.queue.isEmpty()) {
            return;
        }
        st.planTick = tick;
        st.planChunkX = pcx;
        st.planChunkZ = pcz;
        st.planDirX = dir[0];
        st.planDirZ = dir[1];
        st.queue.clear();
        ChunkProviderServer cps = world.theChunkProviderServer;
        AnvilChunkLoader disk = cps.currentChunkLoader instanceof AnvilChunkLoader
            ? (AnvilChunkLoader) cps.currentChunkLoader
            : null;
        double ticks = EhConfig.pregenLookaheadSeconds * 20;
        int fcx = (int) Math.floor(player.posX + st.velX * ticks) >> 4;
        int fcz = (int) Math.floor(player.posZ + st.velZ * ticks) >> 4;
        int r = view + EhConfig.pregenRadius;
        Set<Long> seen = new HashSet<>();
        for (int[] c : new int[][] { { pcx, pcz }, { fcx, fcz } }) {
            for (int x = c[0] - r; x <= c[0] + r; x++) {
                for (int z = c[1] - r; z <= c[1] + r; z++) {
                    long key = ChunkCoordIntPair.chunkXZ2Int(x, z);
                    // Кольцо сверх дальности — только впереди: позади и сбоку чанки скоро не понадобятся
                    int near = Math.min(
                        Math.max(Math.abs(x - pcx), Math.abs(z - pcz)),
                        Math.max(Math.abs(x - fcx), Math.abs(z - fcz)));
                    if (EhConfig.viewFirst && near > view
                        && (x - pcx) * dir[0] + (z - pcz) * dir[1]
                            <= 0.3 * Math.max(Math.abs(x - pcx), Math.abs(z - pcz))) {
                        continue;
                    }
                    if (!seen.add(key) || cps.chunkExists(x, z)) {
                        continue;
                    }
                    // С диска чанк грузит асинхронный путь Forge, генерировать его не нужно
                    if (disk != null && disk.chunkExists(world, x, z)) {
                        continue;
                    }
                    long dx = x - pcx, dz = z - pcz;
                    long order = EhConfig.viewFirst
                        ? (long) (ViewOrder.score(player.posX, player.posZ, dir[0], dir[1], x, z) * 1024)
                        : dx * dx + dz * dz;
                    st.queue.add(new long[] { order, x, z });
                }
            }
        }
        // Дальние первыми снимаются с конца
        Collections.sort(st.queue, (a, b) -> Long.compare(b[0], a[0]));
        // Высокий мир: n колонок света держат рельеф ≈ (√n + 4)², в работе — часть запаса
        int limit = GenBudget.queue(ExtendedHeight.getRange(world));
        if (st.queue.size() > limit) {
            st.queue.subList(0, st.queue.size() - limit)
                .clear();
        }
        // G5: рельеф всей очереди — в пул потоков сразу, ближние первыми
        if (cps.currentChunkProvider instanceof IParallelTerrain) {
            IParallelTerrain terrain = (IParallelTerrain) cps.currentChunkProvider;
            // В пул — только ближайшие по порядку: остальное поставит следующий план, если ещё понадобится
            for (int i = st.queue.size() - 1; i >= Math.max(0, st.queue.size() - PREFETCH_AHEAD); i--) {
                long[] c = st.queue.get(i);
                TerrainPool.prefetch(world, terrain, (int) c[1], (int) c[2]);
            }
        }
    }

    /** Генерирует из очереди: начинает чанк, пока не исчерпан бюджет и чанк помещается в остаток тика */
    private long generate(WorldServer world, PlayerState st, long deadline) {
        ChunkProviderServer cps = world.theChunkProviderServer;
        Set<Long> mine = prepared.computeIfAbsent(world.provider.dimensionId, d -> new HashSet<>());
        // Чанк не делится: бюджет ограничивает начало, остаток до 50 мс — конец
        long slackEnd = tickStart + TICK_NANOS - MARGIN_NANOS;
        while (!st.queue.isEmpty()) {
            long t = System.nanoTime();
            if (t >= deadline || t + chunkNanos > slackEnd) {
                // Оценка после одного дорогого чанка не должна запретить генерацию навсегда
                chunkNanos *= 0.95;
                break;
            }
            int i = nextReady(world, cps, st.queue);
            if (i < 0) {
                break;
            }
            long[] c = st.queue.remove(i);
            int x = (int) c[1], z = (int) c[2];
            Chunk chunk = cps.loadChunk(x, z);
            generatedTotal++;
            mine.add(ChunkCoordIntPair.chunkXZ2Int(x, z));
            // Свет готовых соседей, как тик активного чанка: чанк сразу годится к отправке
            lightAround(cps, x, z);
            long cost = System.nanoTime() - t;
            chunkNanos = 0.8 * chunkNanos + 0.2 * cost;
            spentNanos += cost;
            if (chunk == null) {
                break;
            }
        }
        return deadline;
    }

    /** Ближайший кандидат, которого не придётся ждать у пула; уже загруженные убираются; -1 — таких нет */
    private static int nextReady(WorldServer world, ChunkProviderServer cps, List<long[]> queue) {
        IParallelTerrain terrain = cps.currentChunkProvider instanceof IParallelTerrain
            ? (IParallelTerrain) cps.currentChunkProvider
            : null;
        for (int i = queue.size() - 1; i >= 0; i--) {
            long[] c = queue.get(i);
            int x = (int) c[1], z = (int) c[2];
            if (cps.chunkExists(x, z)) {
                queue.remove(i);
                continue;
            }
            // Пул ещё считает: главный поток не ждёт, берём следующий
            if (terrain == null || TerrainPool.isReady(world, terrain, x, z)) {
                return i;
            }
        }
        return -1;
    }

    private static void lightAround(ChunkProviderServer cps, int x, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (cps.chunkExists(x + dx, z + dz)) {
                    Chunk c = cps.provideChunk(x + dx, z + dz);
                    if (c.isTerrainPopulated && !c.isLightPopulated) {
                        c.func_150804_b(false);
                    }
                }
            }
        }
    }

    /** Подготовленные чанки, которых никто не ждёт (далеко от игрока и от точки упреждения), выгружает ваниль */
    private void cleanup(MinecraftServer server, int view, boolean pressure) {
        int keep = view + EhConfig.pregenRadius + 1;
        double ticks = EhConfig.pregenLookaheadSeconds * 20;
        for (WorldServer world : server.worldServers) {
            Set<Long> mine = prepared.get(world.provider.dimensionId);
            if (mine == null || mine.isEmpty()) {
                continue;
            }
            // Точки, около которых чанки нужны: игроки и их упреждённые положения
            List<int[]> points = new ArrayList<>();
            List<int[]> players = new ArrayList<>();
            for (Object o : world.playerEntities) {
                EntityPlayerMP p = (EntityPlayerMP) o;
                PlayerState st = this.players.get(p);
                int px = (int) Math.floor(p.posX) >> 4, pz = (int) Math.floor(p.posZ) >> 4;
                players.add(new int[] { px, pz });
                points.add(new int[] { px, pz });
                if (st != null) {
                    points.add(
                        new int[] { (int) Math.floor(p.posX + st.velX * ticks) >> 4,
                            (int) Math.floor(p.posZ + st.velZ * ticks) >> 4 });
                }
            }
            List<long[]> far = new ArrayList<>();
            Iterator<Long> it = mine.iterator();
            while (it.hasNext()) {
                long key = it.next();
                int x = (int) key, z = (int) (key >> 32);
                if (!world.theChunkProviderServer.chunkExists(x, z)) {
                    it.remove();
                    continue;
                }
                if (distance(players, x, z) <= view) {
                    // Теперь его видит игрок: выгрузку ведёт PlayerManager
                    it.remove();
                    continue;
                }
                int d = distance(points, x, z);
                if (d > keep) {
                    world.theChunkProviderServer.unloadChunksIfNotNearSpawn(x, z);
                    it.remove();
                } else {
                    far.add(new long[] { d, key });
                }
            }
            // Сверх лимита — самые дальние; лимит урезан по памяти для высоких миров
            int max = pressure ? 0 : GenBudget.columns(EhConfig.maxPreparedChunks, ExtendedHeight.getRange(world));
            if (far.size() > max) {
                far.sort((p, q) -> Long.compare(q[0], p[0]));
                for (int i = 0; i < far.size() - max; i++) {
                    long key = far.get(i)[1];
                    world.theChunkProviderServer.unloadChunksIfNotNearSpawn((int) key, (int) (key >> 32));
                    mine.remove(key);
                }
            }
        }
    }

    /** Наименьшее расстояние Чебышёва в чанках до точек */
    private static int distance(List<int[]> points, int x, int z) {
        int best = Integer.MAX_VALUE;
        for (int[] p : points) {
            best = Math.min(best, Math.max(Math.abs(p[0] - x), Math.abs(p[1] - z)));
        }
        return best;
    }

    /** B:throttleChunkGeneration=true в config/hodgepodge.cfg (по умолчанию у Hodgepodge — true) */
    private static boolean hodgepodgeThrottle() {
        File cfg = new File(new File("config"), "hodgepodge.cfg");
        if (!cfg.isFile()) {
            return false;
        }
        Pattern p = Pattern.compile("^\\s*B:\"?throttleChunkGeneration\"?\\s*=\\s*(\\S*)\\s*$");
        try {
            for (String line : Files.readAllLines(cfg.toPath(), StandardCharsets.UTF_8)) {
                Matcher m = p.matcher(line);
                if (m.matches()) {
                    return !"false".equalsIgnoreCase(m.group(1));
                }
            }
        } catch (IOException e) {
            ExtendedHeightMod.LOG.warn("Could not read {}, assuming Hodgepodge's throttleChunkGeneration is on", cfg);
        }
        return true;
    }
}

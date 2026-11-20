package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MathHelper;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** C5: кубический мир клиента — колонки с разреженными кубами из пакетов; диска и подгрузки нет */
public final class ClientCubicWorld {

    static final int NONE = SurfaceIndex.NONE;

    public final World world;
    public final int yLimitLog2;
    public final int minCubeY;
    public final int maxCubeYExcl;
    public final boolean hasSky;
    /** Вертикальная дальность сервера (кубы); окно рендера — не выше неё */
    public final int serverVertical;
    /** Колонки клиента: свой учёт (провайдер чанков клиента для незагруженных отдаёт пустышку) */
    private final HashMap<Long, CubicColumn> columns = new HashMap<>();
    /** Последняя найденная колонка */
    private CubicColumn lastCol;
    /** Кубы-секции для Angelica; null — рендер ванильный */
    public CubeRenderTracker renderTracker;

    // ---- счётчики (главный поток клиента) ----
    public long cubesReceived, cubesReplaced, cubesUnloaded, columnsReceived, columnsUnloaded, blockChanges,
        bytesReceived, blockDrops;

    public ClientCubicWorld(World world, int yLimitLog2, int serverVertical) {
        this.world = world;
        this.yLimitLog2 = yLimitLog2;
        this.minCubeY = CubicLimits.minCubeY(yLimitLog2);
        this.maxCubeYExcl = CubicLimits.maxCubeYExcl(yLimitLog2);
        this.hasSky = !world.provider.hasNoSky;
        this.serverVertical = serverVertical;
    }

    public boolean isValidCubeY(int cy) {
        return cy >= minCubeY && cy < maxCubeYExcl;
    }

    CubicColumn attach(Chunk chunk) {
        CubicColumn col = new CubicColumn(this, chunk);
        chunk.isLightPopulated = true;
        chunk.isTerrainPopulated = true;
        columns.put(colKey(col.cx, col.cz), col);
        lastCol = null;
        return col;
    }

    /** Колонка клиента или null (не пришла) */
    /** C7: ключ колонки с перемешанными битами: у chunkXZ2Int хеш Long — x ^ z, корзины вырождались в деревья */
    private static long colKey(int cx, int cz) {
        return ChunkCoordIntPair.chunkXZ2Int(cx, cz) * 0x9E3779B97F4A7C15L;
    }

    public CubicColumn peekColumn(int cx, int cz) {
        CubicColumn c = lastCol;
        if (c != null && c.cx == cx && c.cz == cz) {
            return c;
        }
        c = columns.get(colKey(cx, cz));
        if (c != null) {
            lastCol = c;
        }
        return c;
    }

    public Collection<CubicColumn> columns() {
        return columns.values();
    }

    public Cube peekCube(int cx, int cy, int cz) {
        CubicColumn col = peekColumn(cx, cz);
        return col == null ? null : col.get(cy);
    }

    /** Все кубы коробки пришли; кубы за пределом Y не мешают */
    public boolean cubesLoaded(int x0, int y0, int z0, int x1, int y1, int z1) {
        y0 = Math.max(y0, minCubeY);
        y1 = Math.min(y1, maxCubeYExcl - 1);
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                CubicColumn col = peekColumn(x, z);
                if (col == null) {
                    return false;
                }
                for (int y = y0; y <= y1; y++) {
                    if (col.get(y) == null) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Кубы 3×3×3 вокруг точки пришли: игрок и сущности не двигаются в незагруженное */
    public boolean aroundLoaded(double x, double y, double z) {
        int cx = MathHelper.floor_double(x) >> 4, cy = MathHelper.floor_double(y) >> 4,
            cz = MathHelper.floor_double(z) >> 4;
        return cubesLoaded(cx - 1, cy - 1, cz - 1, cx + 1, cy + 1, cz + 1);
    }

    boolean canUpdateEntity(Entity e) {
        // Игроков ведут пакеты и своя проверка в onUpdate
        return e instanceof EntityPlayer || aroundLoaded(e.posX, e.posY, e.posZ);
    }

    /** Небо ли клетка без хранилища: куб выше верха неба столбика (из пакета колонки) */
    boolean isSky(CubicColumn col, int x, int y, int z) {
        int[] t = col.skyTop;
        if (t == null) {
            return true;
        }
        int top = t[(z & 15) << 4 | (x & 15)];
        return top == NONE || (y >> 4) > top;
    }

    /** Свет нового хранилища на клиенте — как у куба без него */
    void fillDefault(CubicColumn col, Cube cube) {
        ExtendedBlockStorage ebs = cube.storage();
        if (ebs == null || !hasSky || ebs.getSkylightArray() == null) {
            return;
        }
        byte[] sky = ebs.getSkylightArray().data;
        for (int i = 0; i < 4096; i++) {
            if (isSky(col, i & 15, cube.cy << 4, i >> 4 & 15)) {
                sky[i >> 1] |= (byte) ((i & 1) == 0 ? 0x0F : 0xF0);
            }
        }
    }

    /** Высота осадков: над первым блоком, мешающим движению, или жидкостью; по верху неба и загруженному кубу */
    int precipitationHeight(CubicColumn col, int x, int z) {
        int[] t = col.skyTop;
        int top = t == null ? NONE : t[z << 4 | x];
        if (top == NONE) {
            return minCubeY << 4;
        }
        Cube c = col.get(top);
        ExtendedBlockStorage ebs = c == null ? null : c.storage();
        if (ebs != null) {
            for (int y = 15; y >= 0; y--) {
                Material m = ebs.getBlockByExtId(x, y, z)
                    .getMaterial();
                if (m.blocksMovement() || m.isLiquid()) {
                    return (top << 4) + y + 1;
                }
            }
        }
        return (top + 1) << 4;
    }

    // ---- блоки ----

    ExtendedBlockStorage sectionRead(CubicColumn col, int cy) {
        Cube c = col.get(cy);
        return c == null ? null : c.storage();
    }

    /** Перед setBlock: только в пришедший куб; хранилище для не-воздуха */
    boolean prepareSetBlock(CubicColumn col, int y, Block block) {
        Cube c = col.get(y >> 4);
        if (c == null) {
            blockDrops++;
            return false;
        }
        if (block != net.minecraft.init.Blocks.air) {
            col.storageForWrite(c);
        }
        return true;
    }

    boolean prepareLight(CubicColumn col, int y) {
        Cube c = col.get(y >> 4);
        return c != null && c.storage() != null;
    }

    // ---- сущности: по колонке и cy, без связи с приходом кубов ----

    void addEntity(CubicColumn col, Entity e) {
        col.chunk.hasEntities = true;
        int cy = MathHelper.floor_double(e.posY / 16.0D);
        cy = Math.max(minCubeY, Math.min(maxCubeYExcl - 1, cy));
        e.addedToChunk = true;
        e.chunkCoordX = col.cx;
        e.chunkCoordY = cy;
        e.chunkCoordZ = col.cz;
        col.clientList(cy, true)
            .add(e);
    }

    void removeEntity(CubicColumn col, Entity e, int cy) {
        List<Entity> l = col.clientList(cy, false);
        if (l != null && l.remove(e)) {
            return;
        }
        for (List<Entity> other : col.clientLists()) {
            if (other.remove(e)) {
                return;
            }
        }
    }

    List entityList(CubicColumn col, int cy) {
        List<Entity> l = col.clientList(cy, false);
        return l == null ? java.util.Collections.emptyList() : l;
    }

    /** Колонка уходит: её сущности снимаются с мира (как ванильный onChunkUnload), кубы забываются */
    void unloadColumn(CubicColumn col) {
        List<Entity> all = new ArrayList<>();
        for (List<Entity> l : col.clientLists()) {
            all.addAll(l);
        }
        if (!all.isEmpty()) {
            world.unloadEntities(all);
        }
        if (col.clientEntities != null) {
            col.clientEntities.clear();
        }
        for (Cube c : col.cubeList()) {
            col.remove(c);
            if (renderTracker != null) {
                renderTracker.cubeUnloaded(c.cx, c.cy, c.cz);
            }
        }
        long key = colKey(col.cx, col.cz);
        if (columns.get(key) == col) {
            columns.remove(key);
        }
        lastCol = null;
    }

    /** Колонка клиента чанка или null */
    public static CubicColumn columnOf(Chunk chunk) {
        Object col = chunk == null ? null : ((io.github.extendedheight.core.ICubicChunk) chunk).eh$cubic();
        return col instanceof CubicColumn ? (CubicColumn) col : null;
    }

    /** Вставка или замена куба из пакета */
    public Cube putCube(CubicColumn col, int cy, ExtendedBlockStorage ebs) {
        Cube c = new Cube(col.cx, cy, col.cz);
        c.setClientStorage(ebs);
        c.setState(CubeState.LOADED);
        if (col.get(cy) != null) {
            cubesReplaced++;
        } else if (renderTracker != null) {
            renderTracker.cubeLoaded(col.cx, cy, col.cz);
        }
        col.put(c);
        cubesReceived++;
        return c;
    }

    /** Куб забыт клиентом */
    public boolean removeCube(CubicColumn col, int cy) {
        Cube c = col.get(cy);
        if (c == null) {
            return false;
        }
        col.remove(c);
        c.setState(CubeState.STORED);
        if (renderTracker != null) {
            renderTracker.cubeUnloaded(col.cx, cy, col.cz);
        }
        cubesUnloaded++;
        return true;
    }

    /** Верх неба колонки из пакета; возвращает прежний */
    public int[] setTops(CubicColumn col, int[] tops) {
        int[] old = col.skyTop;
        col.setSkyTops(tops);
        return old;
    }

    public int loadedCubeCount() {
        int n = 0;
        for (CubicColumn col : columns.values()) {
            n += col.cubeCount();
        }
        return n;
    }

    /** Байт массивов кубов клиента (оценка памяти данных) */
    public long dataBytes() {
        long n = 0;
        for (CubicColumn col : columns.values()) {
            for (Cube c : col.cubeList()) {
                n += Cube.storageBytes(c.storage());
            }
        }
        return n;
    }

    public String stats() {
        return "cubes " + loadedCubeCount()
            + ", columns "
            + columns.size()
            + ", received "
            + cubesReceived
            + " (replaced "
            + cubesReplaced
            + "), unloaded "
            + cubesUnloaded
            + ", columns received "
            + columnsReceived
            + ", columns unloaded "
            + columnsUnloaded
            + ", block changes "
            + blockChanges
            + ", block drops "
            + blockDrops
            + ", raw MB "
            + (bytesReceived >> 20);
    }
}

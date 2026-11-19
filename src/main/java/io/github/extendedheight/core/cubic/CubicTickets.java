package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraftforge.common.ForgeChunkManager;
import net.minecraftforge.common.ForgeChunkManager.Ticket;

import com.google.common.collect.ImmutableSetMultimap;

import io.github.extendedheight.ExtendedHeightMod;

/** C6: тикеты Forge по колонкам — держим кубы с тайлами и соседей ±1 (до 64 на колонку) и кубы forceCube */
public final class CubicTickets {

    /** Кубов на колонку с тикетом не больше */
    public static final int MAX_PER_COLUMN = 64;
    /** Ключ данных тикета: тройки (cx, cy, cz) явно выбранных кубов */
    static final String KEY = "ehCubes";
    /** Пересчёт удерживаемых кубов раз в столько тиков */
    private static final int EVERY = 20;

    private final CubicWorld w;
    /** Удерживаемые кубы (ключ — CubePos) */
    private Set<CubePos> held = new HashSet<>();
    /** Загруженные удерживаемые кубы: тикают как ванильные чанки с тикетом */
    private final List<Cube> heldLoaded = new ArrayList<>();
    private int ticks;
    private final Set<Long> warned = new HashSet<>();

    // ---- счётчики ----
    public long columns, overLimit, loads;

    CubicTickets(CubicWorld w) {
        this.w = w;
    }

    /** Куб удерживается тикетом: выгрузка его пропускает */
    boolean holds(Cube c) {
        return !held.isEmpty() && held.contains(new CubePos(c.cx, c.cy, c.cz));
    }

    /** Загруженные удерживаемые кубы (снимок прошлого пересчёта) */
    List<Cube> heldCubes() {
        if (held.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        heldLoaded.clear();
        for (CubePos p : held) {
            Cube c = w.peekCube(p.cx, p.cy, p.cz);
            if (c != null) {
                heldLoaded.add(c);
            }
        }
        return heldLoaded;
    }

    /** Раз в секунду — какие кубы держать; каждый тик — недостающие загрузить (с диска или из конвейера) */
    void tick(long deadline) {
        if (++ticks % EVERY != 1) {
            loadMissing(deadline);
            return;
        }
        ImmutableSetMultimap<ChunkCoordIntPair, Ticket> forced = ForgeChunkManager.getPersistentChunksFor(w.world);
        if (forced.isEmpty()) {
            held = new HashSet<>();
            return;
        }
        Set<CubePos> next = new HashSet<>();
        columns = 0;
        for (Map.Entry<ChunkCoordIntPair, Collection<Ticket>> e : forced.asMap()
            .entrySet()) {
            ChunkCoordIntPair pos = e.getKey();
            CubicColumn col = w.peekColumn(pos.chunkXPos, pos.chunkZPos);
            if (col == null) {
                continue;
            }
            columns++;
            next.addAll(cubesFor(col, e.getValue()));
        }
        held = next;
        loadMissing(deadline);
    }

    private void loadMissing(long deadline) {
        for (CubePos p : held) {
            if (w.peekCube(p.cx, p.cy, p.cz) == null) {
                loads++;
                if (!w.ensureCubeFor(p.cx, p.cy, p.cz, deadline)) {
                    return;
                }
            }
        }
    }

    /** Кубы колонки: явные кубы тикетов, затем кубы с тайлами, затем их соседи ±1; не больше 64 */
    private List<CubePos> cubesFor(CubicColumn col, Collection<Ticket> tickets) {
        List<CubePos> out = new ArrayList<>();
        Set<Integer> taken = new HashSet<>();
        for (Ticket t : tickets) {
            NBTTagCompound d = t.getModData();
            int[] a = d == null ? null : d.getIntArray(KEY);
            if (a == null) {
                continue;
            }
            for (int i = 0; i + 2 < a.length; i += 3) {
                if (a[i] == col.cx && a[i + 2] == col.cz && w.isValidCubeY(a[i + 1]) && taken.add(a[i + 1])) {
                    out.add(new CubePos(col.cx, a[i + 1], col.cz));
                }
            }
        }
        TreeSet<Integer> tiles = new TreeSet<>();
        for (int cy : col.tileCubes) {
            tiles.add(cy);
        }
        for (Object o : col.chunk.chunkTileEntityMap.values()) {
            tiles.add(((TileEntity) o).yCoord >> 4);
        }
        for (int pass = 0; pass < 2; pass++) {
            for (int cy : tiles) {
                for (int d = pass == 0 ? 0 : -1; d <= (pass == 0 ? 0 : 1); d++) {
                    int y = cy + d;
                    if (!w.isValidCubeY(y) || taken.contains(y)) {
                        continue;
                    }
                    if (out.size() >= MAX_PER_COLUMN) {
                        warnOver(col, tiles.size());
                        return out;
                    }
                    taken.add(y);
                    out.add(new CubePos(col.cx, y, col.cz));
                }
            }
        }
        return out;
    }

    private void warnOver(CubicColumn col, int tileCubes) {
        overLimit++;
        if (warned.add(ChunkCoordIntPair.chunkXZ2Int(col.cx, col.cz)) && warned.size() <= 100) {
            ExtendedHeightMod.LOG.warn(
                "Cubic dim {}: chunk loader column {},{} has tiles in {} cubes; only {} cubes are kept loaded",
                w.world.provider.dimensionId,
                col.cx,
                col.cz,
                tileCubes,
                MAX_PER_COLUMN);
        }
    }

    // ---- API: явный выбор кубов ----

    /** Держать куб тикетом: тройка в данных тикета и колонка в тикете */
    public static void forceCube(Ticket ticket, int cx, int cy, int cz) {
        NBTTagCompound d = ticket.getModData();
        int[] a = d.getIntArray(KEY);
        for (int i = 0; i + 2 < a.length; i += 3) {
            if (a[i] == cx && a[i + 1] == cy && a[i + 2] == cz) {
                ForgeChunkManager.forceChunk(ticket, new ChunkCoordIntPair(cx, cz));
                return;
            }
        }
        int[] b = java.util.Arrays.copyOf(a, a.length + 3);
        b[a.length] = cx;
        b[a.length + 1] = cy;
        b[a.length + 2] = cz;
        d.setIntArray(KEY, b);
        ForgeChunkManager.forceChunk(ticket, new ChunkCoordIntPair(cx, cz));
    }

    /** Отпустить куб; колонка уходит из тикета, если в нём не осталось её кубов */
    public static void unforceCube(Ticket ticket, int cx, int cy, int cz) {
        NBTTagCompound d = ticket.getModData();
        int[] a = d.getIntArray(KEY);
        int[] b = new int[a.length];
        int n = 0;
        boolean columnLeft = false;
        for (int i = 0; i + 2 < a.length; i += 3) {
            if (a[i] == cx && a[i + 1] == cy && a[i + 2] == cz) {
                continue;
            }
            columnLeft |= a[i] == cx && a[i + 2] == cz;
            b[n++] = a[i];
            b[n++] = a[i + 1];
            b[n++] = a[i + 2];
        }
        d.setIntArray(KEY, java.util.Arrays.copyOf(b, n));
        if (!columnLeft) {
            ForgeChunkManager.unforceChunk(ticket, new ChunkCoordIntPair(cx, cz));
        }
    }

    public int heldCount() {
        return held.size();
    }

    public String stats() {
        return "columns " + columns + ", held " + held.size() + ", loads " + loads + ", over limit " + overLimit;
    }
}

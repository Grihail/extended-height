package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** Колонка кубического мира: ванильный Chunk-оболочка, таблица кубов, индекс поверхности, окно 0…255 */
public final class CubicColumn {

    public final CubicWorld world;
    public final Chunk chunk;
    public final int cx;
    public final int cz;
    final CubeTable cubes = new CubeTable();
    public SurfaceIndex surface = new SurfaceIndex();
    /** Прочие ключи записи Pending (долги света пишутся отдельно) */
    public NBTTagCompound pending;
    /** C4: сгенерированные кубы колонки (cy), в том числе выгруженные */
    public IntervalSet generated = new IntervalSet();
    /** C4: долги света — сгенерированные кубы, которые надо пересветить при загрузке */
    public IntervalSet lightDebts = new IntervalSet();
    /** C4: верх неба по столбикам в кубах (индекс и несгенерированная земля); null — не считан */
    int[] skyTop;
    /** C4: точный верх непрозрачного по столбикам (y), годен при topValid */
    final int[] topY = new int[256];
    boolean topValid;
    /** C4: куб подсказки поверхности по столбикам (NONE — нет); null — не считан */
    int[] hintCubes;
    /** cy кубов с тайлами (для тикетов, C6) */
    public int[] tileCubes = new int[0];
    /** Корень ChunkDataEvent с Level для чужих модов */
    public NBTTagCompound modsRoot;
    /** Свои пустые списки окна: стоят там, где куб 0…15 не загружен */
    private final List[] ownLists;
    /** C6: наименьший и наибольший cy загруженных кубов (годны при непустой таблице) */
    private int minCy = Integer.MAX_VALUE, maxCy = Integer.MIN_VALUE;
    /** C6: метка тика погоды */
    int tickStamp;
    /** Очередь чужого populate: колонка в ней и её оценка */
    boolean populateQueued;
    double populateScore;
    /** Последний найденный куб: соседние вызовы getBlock обычно в нём */
    private Cube last;
    /** C5: клиентский мир колонки; null — колонка сервера (тогда world не null) */
    public final ClientCubicWorld client;
    /** C5, клиент: сущности по cy, не зависят от загрузки кубов (сервер шлёт их по колонкам) */
    Map<Integer, List<Entity>> clientEntities;

    CubicColumn(CubicWorld world, Chunk chunk) {
        this.world = world;
        this.client = null;
        this.chunk = chunk;
        this.cx = chunk.xPosition;
        this.cz = chunk.zPosition;
        this.ownLists = chunk.entityLists.clone();
    }

    /** C5: колонка клиентского мира */
    CubicColumn(ClientCubicWorld client, Chunk chunk) {
        this.world = null;
        this.client = client;
        this.chunk = chunk;
        this.cx = chunk.xPosition;
        this.cz = chunk.zPosition;
        this.ownLists = chunk.entityLists.clone();
    }

    /** C5: верх неба по столбикам в кубах (сервер — текущий, клиент — из пакета колонки); null — неизвестен */
    public int[] skyTops() {
        return client != null ? skyTop : world.light.tops(this);
    }

    /** C5, клиент: верх неба из пакета колонки */
    void setSkyTops(int[] tops) {
        skyTop = tops;
    }

    /** Загруженный куб или null; без диска */
    public Cube get(int cy) {
        Cube c = last;
        if (c != null && c.cy == cy) {
            return c;
        }
        c = cubes.get(cy);
        if (c != null) {
            last = c;
        }
        return c;
    }

    public int cubeCount() {
        return cubes.size();
    }

    public List<Cube> cubeList() {
        return cubes.list();
    }

    /** C6: наименьший cy загруженного куба */
    public int minCy() {
        return minCy;
    }

    /** C6: наибольший cy загруженного куба */
    public int maxCy() {
        return maxCy;
    }

    void put(Cube cube) {
        cubes.put(cube);
        minCy = Math.min(minCy, cube.cy);
        maxCy = Math.max(maxCy, cube.cy);
        topValid = false;
        updateWindow(cube.cy);
    }

    void remove(Cube cube) {
        cubes.remove(cube.cy);
        topValid = false;
        if (cube.cy == minCy || cube.cy == maxCy) {
            // Край ушёл: пересчёт по таблице (кубов в колонке десятки)
            minCy = Integer.MAX_VALUE;
            maxCy = Integer.MIN_VALUE;
            for (Cube c : cubes.list()) {
                minCy = Math.min(minCy, c.cy);
                maxCy = Math.max(maxCy, c.cy);
            }
        }
        if (last == cube) {
            last = null;
        }
        updateWindow(cube.cy);
    }

    /** Окно 0…15: хранилище и список сущностей куба или null и свой пустой список */
    void updateWindow(int cy) {
        if (cy < 0 || cy >= 16) {
            return;
        }
        Cube c = cubes.get(cy);
        chunk.getBlockStorageArray()[cy] = c == null ? null : c.storage();
        if (client == null) {
            // Клиент держит сущности в своей карте: списки окна остаются пустыми
            chunk.entityLists[cy] = c == null ? ownLists[cy] : c.entityList;
        }
    }

    /** Хранилище для записи блока; создаётся пустое, окно обновляется */
    ExtendedBlockStorage storageForWrite(Cube cube) {
        if (cube.storage() == null) {
            if (client != null) {
                cube.storageForWrite(client.hasSky);
                client.fillDefault(this, cube);
            } else {
                cube.storageForWrite(world.hasSky);
                // Свет нового хранилища — как у куба без него: небо 15 выше верха, иначе 0
                world.light.fillDefault(this, cube);
            }
            updateWindow(cube.cy);
        }
        return cube.storage();
    }

    // ---- C5: сущности клиентской колонки ----

    /** Список сущностей cy (клиент); create — создать пустой */
    List<Entity> clientList(int cy, boolean create) {
        if (clientEntities == null) {
            if (!create) {
                return null;
            }
            clientEntities = new HashMap<>();
        }
        List<Entity> l = clientEntities.get(cy);
        if (l == null && create) {
            l = new ArrayList<>(2);
            clientEntities.put(cy, l);
        }
        return l;
    }

    /** Все списки сущностей клиентской колонки */
    Collection<List<Entity>> clientLists() {
        return clientEntities == null ? Collections.<List<Entity>>emptyList() : clientEntities.values();
    }

    /** heightMap для чужих модов: верх непрозрачного по индексу, зажатый в 0…256 */
    public void refreshHeights() {
        int[] hm = chunk.heightMap;
        for (int i = 0; i < 256; i++) {
            hm[i] = heightAt(i & 15, i >> 4);
        }
        Arrays.fill(chunk.precipitationHeightMap, -999);
        finishHeights();
    }

    /** Только столбики, где куб cy — верхний: вставка другого куба высоты не меняет */
    void refreshHeightsFor(int cy) {
        int[] hm = chunk.heightMap;
        boolean changed = false;
        for (int i = 0; i < 256; i++) {
            if (surface.topCube(i & 15, i >> 4) == cy) {
                hm[i] = heightAt(i & 15, i >> 4);
                chunk.precipitationHeightMap[i] = -999;
                changed = true;
            }
        }
        if (changed) {
            finishHeights();
        }
    }

    private int heightAt(int x, int z) {
        int top = surface.topCube(x, z);
        if (top == SurfaceIndex.NONE || top < 0) {
            return 0;
        }
        if (top >= 16) {
            return 256;
        }
        Cube c = get(top);
        return c != null && c.storage() != null ? exactTop(c.storage(), x, z) + 1 : (top << 4) + 16;
    }

    private void finishHeights() {
        int min = Integer.MAX_VALUE;
        for (int h : chunk.heightMap) {
            min = Math.min(min, h);
        }
        chunk.heightMapMinimum = min;
    }

    /** Верхний непрозрачный y в загруженном кубе или низ куба - 1 */
    private static int exactTop(ExtendedBlockStorage ebs, int x, int z) {
        for (int y = 15; y >= 0; y--) {
            Block b = ebs.getBlockByExtId(x, y, z);
            if (b.getLightOpacity() > 0) {
                return ebs.getYLocation() + y;
            }
        }
        return ebs.getYLocation() - 1;
    }

    /** Маски куба после правок: пересчёт, индекс, высоты окна */
    void refreshMasks(Cube cube) {
        if (!cube.masksStale) {
            return;
        }
        cube.masksStale = false;
        cube.recalcMasks();
        surface.setCube(cube.cy, cube.opaqueMask(), cube.nonAirMask());
        if (cube.cy >= 0) {
            // Верх мог опуститься ниже куба: пересчёт всей колонки
            refreshHeights();
        }
    }
}

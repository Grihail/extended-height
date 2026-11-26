package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.entity.IEntityLivingData;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.util.MathHelper;
import net.minecraft.world.SpawnerAnimals;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.event.ForgeEventFactory;

import cpw.mods.fml.common.eventhandler.Event.Result;

/** C6: спавн мобов по загруженным кубам около игрока по высоте, как ванильный SpawnerAnimals, без обхода столба */
public final class CubicSpawner {

    /** Полуразмер области по горизонтали (ваниль — 8, край не спавнит) */
    private static final int REACH_H = 8;
    /** Предел времени спавна за тик: остаток колонок — в следующий раз */
    private static final long BUDGET_NANOS = 3_000_000L;

    private final CubicWorld w;
    /** Колонки области: пары (cx, cz) и вертикаль игрока (cy, v) */
    private final List<int[]> spots = new ArrayList<>();

    // ---- счётчики ----
    public long passes, attempts, spawned, budgetCuts, nanos, maxNanos;
    public int lastCap, lastCubes;

    CubicSpawner(CubicWorld w) {
        this.w = w;
    }

    /** Замена SpawnerAnimals.findChunksForSpawning: число заспавненных */
    int spawn(boolean hostile, boolean peaceful, boolean animals, int h) {
        if (!hostile && !peaceful) {
            return 0;
        }
        long t0 = System.nanoTime();
        long deadline = t0 + BUDGET_NANOS;
        WorldServer world = w.world;
        spots.clear();
        Set<Long> seen = world.playerEntities.size() > 1 ? new HashSet<>() : null;
        int cubes = 0;
        for (Object o : world.playerEntities) {
            EntityPlayer p = (EntityPlayer) o;
            int pcx = MathHelper.floor_double(p.posX) >> 4;
            int pcy = MathHelper.floor_double(p.posY) >> 4;
            int pcz = MathHelper.floor_double(p.posZ) >> 4;
            int v = w.updates.activeV(p, h);
            for (int dx = -REACH_H; dx <= REACH_H; dx++) {
                for (int dz = -REACH_H; dz <= REACH_H; dz++) {
                    boolean edge = Math.abs(dx) == REACH_H || Math.abs(dz) == REACH_H;
                    if (seen != null) {
                        // Несколько игроков: кубы считаются один раз
                        for (int cy = pcy - v; cy <= pcy + v; cy++) {
                            if (seen.add(key(pcx + dx, cy, pcz + dz))) {
                                cubes++;
                            }
                        }
                    } else {
                        cubes += 2 * v + 1;
                    }
                    if (!edge) {
                        spots.add(new int[] { pcx + dx, pcz + dz, pcy, v });
                    }
                }
            }
        }
        lastCubes = cubes;
        passes++;
        int total = 0;
        ChunkCoordinates spawn = world.getSpawnPoint();
        CubicAccess.beginNoLoad();
        try {
            for (EnumCreatureType type : EnumCreatureType.values()) {
                if (type.getPeacefulCreature() && !peaceful || !type.getPeacefulCreature() && !hostile
                    || type.getAnimal() && !animals) {
                    continue;
                }
                // Плотность ванили: предел на 16 кубов высоты колонки
                int cap = type.getMaxNumberOfCreature() * cubes / (256 * 16);
                if (type == EnumCreatureType.monster) {
                    lastCap = cap;
                }
                if (world.countEntities(type, true) > cap) {
                    continue;
                }
                Collections.shuffle(spots, world.rand);
                for (int[] s : spots) {
                    if (System.nanoTime() > deadline) {
                        budgetCuts++;
                        return total;
                    }
                    total += spawnAt(world, type, s, spawn);
                }
            }
        } finally {
            CubicAccess.endNoLoad();
            long dt = System.nanoTime() - t0;
            nanos += dt;
            maxNanos = Math.max(maxNanos, dt);
            spawned += total;
        }
        return total;
    }

    private static long key(int cx, int cy, int cz) {
        return ((long) cx & 0x1FFFFF) << 42 | ((long) cy & 0x1FFFFF) << 21 | (long) cz & 0x1FFFFF;
    }

    /** Одна колонка: случайный загруженный куб по высоте игрока, точка и до трёх стай по четыре попытки */
    private int spawnAt(WorldServer world, EnumCreatureType type, int[] s, ChunkCoordinates spawn) {
        int cy = s[2] - s[3] + world.rand.nextInt(2 * s[3] + 1);
        Cube c = w.peekCube(s[0], cy, s[1]);
        ExtendedBlockStorage ebs = c == null ? null : c.storage();
        if (ebs == null || ebs.isEmpty()) {
            return 0;
        }
        int lx = world.rand.nextInt(16), ly = world.rand.nextInt(16), lz = world.rand.nextInt(16);
        Block b = ebs.getBlockByExtId(lx, ly, lz);
        if (b.isNormalCube() || b.getMaterial() != type.getCreatureMaterial()) {
            return 0;
        }
        int x0 = (s[0] << 4) + lx, y0 = (cy << 4) + ly, z0 = (s[1] << 4) + lz;
        int count = 0;
        for (int group = 0; group < 3; group++) {
            int x = x0, y = y0, z = z0;
            BiomeGenBase.SpawnListEntry entry = null;
            IEntityLivingData data = null;
            for (int k = 0; k < 4; k++) {
                x += world.rand.nextInt(6) - world.rand.nextInt(6);
                z += world.rand.nextInt(6) - world.rand.nextInt(6);
                attempts++;
                // Точка и кубы вокруг неё загружены: моб не замрёт и не потянет кубы
                if (!w.cubesLoaded((x - 1) >> 4, (y - 1) >> 4, (z - 1) >> 4, (x + 1) >> 4, (y + 2) >> 4, (z + 1) >> 4)
                    || !SpawnerAnimals.canCreatureTypeSpawnAtLocation(type, world, x, y, z)) {
                    continue;
                }
                float fx = x + 0.5F, fy = y, fz = z + 0.5F;
                if (world.getClosestPlayer(fx, fy, fz, 24.0D) != null) {
                    continue;
                }
                float ddx = fx - spawn.posX, ddy = fy - spawn.posY, ddz = fz - spawn.posZ;
                if (ddx * ddx + ddy * ddy + ddz * ddz < 576.0F) {
                    continue;
                }
                if (entry == null) {
                    // Правила спавна по высоте (api/gen/HeightSpawns); без них — ванильный выбор
                    entry = io.github.extendedheight.core.HeightSpawnIndex.pick(world, type, x, y, z);
                    if (entry == null) {
                        break;
                    }
                }
                EntityLiving e;
                try {
                    e = (EntityLiving) entry.entityClass.getConstructor(World.class)
                        .newInstance(world);
                } catch (Exception ex) {
                    return count;
                }
                e.setLocationAndAngles(fx, fy, fz, world.rand.nextFloat() * 360.0F, 0.0F);
                Result can = ForgeEventFactory.canEntitySpawn(e, world, fx, fy, fz);
                if (can == Result.ALLOW || can == Result.DEFAULT && e.getCanSpawnHere()) {
                    count++;
                    world.spawnEntityInWorld(e);
                    if (!ForgeEventFactory.doSpecialSpawn(e, world, fx, fy, fz)) {
                        data = e.onSpawnWithEgg(data);
                    }
                    if (count >= ForgeEventFactory.getMaxSpawnPackSize(e)) {
                        return count;
                    }
                }
            }
        }
        return count;
    }

    public String stats() {
        return String.format(
            java.util.Locale.ROOT,
            "passes %d, attempts %d, spawned %d, cubes %d, cap %d, budget cuts %d, %.1f ms (max %.2f)",
            passes,
            attempts,
            spawned,
            lastCubes,
            lastCap,
            budgetCuts,
            nanos / 1e6,
            maxNanos / 1e6);
    }
}

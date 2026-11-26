package io.github.extendedheight.core.cubic;

import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.entity.effect.EntityLightningBolt;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.util.MathHelper;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.gen.HeightWeather;
import io.github.extendedheight.core.BiomeLookup;

/** C6: случайные тики, погода и ожидание запланированных тиков — только по загруженным кубам около игроков */
public final class CubicTicks {

    /** Активная область по горизонтали (ванильное activeChunkSet — 7) */
    static final int ACTIVE_H = 7;
    /** По вертикали не больше (проект 8.2) */
    static final int ACTIVE_V = 7;
    /** Дождь ищет препятствие не глубже, блоков */
    private static final int RAIN_DEPTH = 64;
    /** Тик у края загруженного ждёт столько тиков до новой проверки */
    static final int WAIT_TICKS = 20;

    private final CubicWorld w;
    /** Своё ЛКГ, как updateLCG ванили */
    private int lcg = (int) System.nanoTime();
    /** Метка тика: куб и колонка обходятся раз за тик при нескольких игроках */
    private int stamp;

    // ---- счётчики ----
    public long cubesTicked, randomTicks, blockTicks, columnsWeather, weatherSkips, ticksWaited, nanos, maxNanos;

    CubicTicks(CubicWorld w) {
        this.w = w;
    }

    private int next() {
        lcg = lcg * 3 + 1013904223;
        return lcg >> 2;
    }

    /** Вертикальная половина активной области игрока */
    int activeV(EntityPlayer p, int h) {
        int v = p instanceof EntityPlayerMP ? PlayerCubeMap.verticalFor((EntityPlayerMP) p, h)
            : Math.min(CubicWorld.verticalViewDistance, h);
        return Math.max(0, Math.min(ACTIVE_V, v - 1));
    }

    /** Замена WorldServer.func_147456_g: погода по колонкам и случайные тики по кубам активной области */
    void tick(int h) {
        long t0 = System.nanoTime();
        stamp++;
        CubicAccess.beginNoLoad();
        try {
            List players = w.world.playerEntities;
            for (Object o : players) {
                EntityPlayer p = (EntityPlayer) o;
                int pcx = MathHelper.floor_double(p.posX) >> 4;
                int pcy = MathHelper.floor_double(p.posY) >> 4;
                int pcz = MathHelper.floor_double(p.posZ) >> 4;
                int v = activeV(p, h);
                for (int dx = -ACTIVE_H; dx <= ACTIVE_H; dx++) {
                    for (int dz = -ACTIVE_H; dz <= ACTIVE_H; dz++) {
                        CubicColumn col = w.peekColumn(pcx + dx, pcz + dz);
                        if (col == null) {
                            continue;
                        }
                        if (col.tickStamp != stamp) {
                            col.tickStamp = stamp;
                            weather(col);
                        }
                        for (int cy = pcy - v; cy <= pcy + v; cy++) {
                            Cube c = col.get(cy);
                            if (c != null) {
                                tickCube(c);
                            }
                        }
                    }
                }
            }
            // Кубы колонок с тикетами тикают как ванильные чанки с тикетами
            for (Cube c : w.tickets.heldCubes()) {
                tickCube(c);
            }
        } finally {
            CubicAccess.endNoLoad();
        }
        long dt = System.nanoTime() - t0;
        nanos += dt;
        maxNanos = Math.max(maxNanos, dt);
    }

    /** Три случайные клетки куба, как ваниль на секцию */
    private void tickCube(Cube c) {
        if (c.tickStamp == stamp) {
            return;
        }
        c.tickStamp = stamp;
        cubesTicked++;
        ExtendedBlockStorage ebs = c.storage();
        if (ebs == null || !ebs.getNeedsRandomTick()) {
            return;
        }
        int x0 = c.cx << 4, y0 = c.cy << 4, z0 = c.cz << 4;
        for (int k = 0; k < 3; k++) {
            int r = next();
            int x = r & 15, z = r >> 8 & 15, y = r >> 16 & 15;
            randomTicks++;
            Block b = ebs.getBlockByExtId(x, y, z);
            if (b.getTickRandomly()) {
                blockTicks++;
                b.updateTick(w.world, x0 + x, y0 + y, z0 + z, w.world.rand);
            }
        }
    }

    /** Погода колонки по индексу поверхности; верхний куб не загружен — пропуск */
    private void weather(CubicColumn col) {
        if (!w.hasSky) {
            return;
        }
        int x0 = col.cx << 4, z0 = col.cz << 4;
        boolean raining = w.world.isRaining();
        if (w.world.provider.canDoLightning(col.chunk) && w.world.rand.nextInt(100000) == 0
            && raining
            && w.world.isThundering()) {
            int r = next();
            int x = r & 15, z = r >> 8 & 15;
            int y = precipitationY(col, x, z, true);
            if (y != Integer.MIN_VALUE && w.world.canLightningStrikeAt(x0 + x, y, z0 + z)
                && lightningAllowed(x0 + x, y, z0 + z)) {
                w.world.addWeatherEffect(new EntityLightningBolt(w.world, x0 + x, y, z0 + z));
            }
        }
        if (!w.world.provider.canDoRainSnowIce(col.chunk) || w.world.rand.nextInt(16) != 0) {
            return;
        }
        int r = next();
        int x = r & 15, z = r >> 8 & 15;
        int y = precipitationY(col, x, z, true);
        if (y == Integer.MIN_VALUE) {
            weatherSkips++;
            return;
        }
        columnsWeather++;
        int bx = x0 + x, bz = z0 + z;
        // Биом точки осадков (IBiomeAtProvider): то же правило, что у HeightWeather.at и ванильной погоды
        BiomeGenBase biome = BiomeLookup.at(w.world, bx, y, bz);
        if (HeightWeather.providerOf(w.world) != null) {
            HeightWeather.Precipitation kind = HeightWeather.provided(w.world, bx, y, bz, biome);
            if (kind != null) {
                providedWeather(kind, raining, bx, y, bz);
                return;
            }
        }
        if (canFreeze(biome, bx, y - 1, bz)) {
            w.world.setBlock(bx, y - 1, bz, Blocks.ice);
        }
        if (raining && canSnow(biome, bx, y, bz)) {
            w.world.setBlock(bx, y, bz, Blocks.snow_layer);
        }
        if (raining && biome.canSpawnLightningBolt()) {
            w.world.getBlock(bx, y - 1, bz)
                .fillWithRain(w.world, bx, y - 1, bz);
        }
    }

    /** Молния: провайдер погоды по высоте не против (только RAIN или ваниль) */
    private boolean lightningAllowed(int x, int y, int z) {
        if (HeightWeather.providerOf(w.world) == null) {
            return true;
        }
        HeightWeather.Precipitation kind = HeightWeather.provided(w.world, x, y, z, BiomeLookup.at(w.world, x, y, z));
        return kind == null || kind == HeightWeather.Precipitation.RAIN;
    }

    /** Погода клетки по ответу провайдера: снег и лёд, дождь в котлы или ничего */
    private void providedWeather(HeightWeather.Precipitation kind, boolean raining, int x, int y, int z) {
        if (kind == HeightWeather.Precipitation.SNOW) {
            if (freezableWater(x, y - 1, z)) {
                w.world.setBlock(x, y - 1, z, Blocks.ice);
            }
            if (raining && w.world.getSavedLightValue(EnumSkyBlock.Block, x, y, z) < 10
                && w.world.getBlock(x, y, z)
                    .getMaterial() == Material.air
                && Blocks.snow_layer.canPlaceBlockAt(w.world, x, y, z)) {
                w.world.setBlock(x, y, z, Blocks.snow_layer);
            }
        } else if (kind == HeightWeather.Precipitation.RAIN && raining) {
            w.world.getBlock(x, y - 1, z)
                .fillWithRain(w.world, x, y - 1, z);
        }
    }

    /** Стоячая вода у края, без проверки температуры: провайдер сказал «снег» */
    private boolean freezableWater(int x, int y, int z) {
        if (w.world.getSavedLightValue(EnumSkyBlock.Block, x, y, z) >= 10) {
            return false;
        }
        Block b = w.world.getBlock(x, y, z);
        if (b != Blocks.water && b != Blocks.flowing_water || w.world.getBlockMetadata(x, y, z) != 0) {
            return false;
        }
        return w.world.getBlock(x - 1, y, z)
            .getMaterial() != Material.water
            || w.world.getBlock(x + 1, y, z)
                .getMaterial() != Material.water
            || w.world.getBlock(x, y, z - 1)
                .getMaterial() != Material.water
            || w.world.getBlock(x, y, z + 1)
                .getMaterial() != Material.water;
    }

    /** Ванильное canBlockFreezeBody (вода у края), без окна 0…255 */
    private boolean canFreeze(BiomeGenBase biome, int x, int y, int z) {
        if (biome.getFloatTemperature(x, y, z) > 0.15F
            || w.world.getSavedLightValue(EnumSkyBlock.Block, x, y, z) >= 10) {
            return false;
        }
        Block b = w.world.getBlock(x, y, z);
        if (b != Blocks.water && b != Blocks.flowing_water || w.world.getBlockMetadata(x, y, z) != 0) {
            return false;
        }
        return w.world.getBlock(x - 1, y, z)
            .getMaterial() != Material.water
            || w.world.getBlock(x + 1, y, z)
                .getMaterial() != Material.water
            || w.world.getBlock(x, y, z - 1)
                .getMaterial() != Material.water
            || w.world.getBlock(x, y, z + 1)
                .getMaterial() != Material.water;
    }

    /** Ванильное canSnowAtBody с проверкой света, без окна 0…255 */
    private boolean canSnow(BiomeGenBase biome, int x, int y, int z) {
        if (biome.getFloatTemperature(x, y, z) > 0.15F
            || w.world.getSavedLightValue(EnumSkyBlock.Block, x, y, z) >= 10) {
            return false;
        }
        return w.world.getBlock(x, y, z)
            .getMaterial() == Material.air && Blocks.snow_layer.canPlaceBlockAt(w.world, x, y, z);
    }

    /** Высота осадков по индексу и загруженным кубам; верх не загружен — MIN_VALUE (exact) или верх куба */
    int precipitationY(CubicColumn col, int x, int z, boolean exact) {
        int i = z << 4 | x;
        int[] tops = w.light.tops(col);
        int top = Math.max(tops[i], col.surface.topNonAirCube(x, z));
        if (top == SurfaceIndex.NONE) {
            return exact ? Integer.MIN_VALUE : w.minCubeY << 4;
        }
        Cube c = col.get(top);
        if (c == null) {
            return exact ? Integer.MIN_VALUE : (top << 4) + 16;
        }
        int opaqueTop = w.light.topY(col, x, z);
        int floor = Math
            .max((top << 4) + 15 - RAIN_DEPTH, opaqueTop == SurfaceIndex.NONE ? Integer.MIN_VALUE : opaqueTop);
        for (int y = (top << 4) + 15; y >= floor; y--) {
            Cube cc = col.get(y >> 4);
            if (cc == null) {
                return exact ? Integer.MIN_VALUE : y + 1;
            }
            ExtendedBlockStorage ebs = cc.storage();
            if (ebs == null) {
                // Пустой куб целиком
                y = (y >> 4 << 4);
                continue;
            }
            Material m = ebs.getBlockByExtId(x, y & 15, z)
                .getMaterial();
            if (m.blocksMovement() || m.isLiquid()) {
                return y + 1;
            }
        }
        return opaqueTop == SurfaceIndex.NONE ? (exact ? Integer.MIN_VALUE : w.minCubeY << 4) : opaqueTop + 1;
    }

    /** Запланированный тик у края загруженного: ждать (вернуть в очередь), а не тянуть соседние кубы с диска */
    boolean tickReady(NextTickListEntry e) {
        int x = e.xCoord, y = e.yCoord, z = e.zCoord;
        if (w.cubesLoaded((x - 1) >> 4, (y - 1) >> 4, (z - 1) >> 4, (x + 1) >> 4, (y + 1) >> 4, (z + 1) >> 4)) {
            return true;
        }
        if (w.peekCube(x >> 4, y >> 4, z >> 4) != null) {
            // Свой куб загружен, соседний нет: тик ждёт
            ticksWaited++;
            w.requeueTick(e, WAIT_TICKS);
        }
        return false;
    }

    public String stats() {
        return String.format(
            java.util.Locale.ROOT,
            "cubes %d, random %d (blocks %d), weather %d (skipped %d), waited %d, %.1f ms (max %.2f)",
            cubesTicked,
            randomTicks,
            blockTicks,
            columnsWeather,
            weatherSkips,
            ticksWaited,
            nanos / 1e6,
            maxNanos / 1e6);
    }
}

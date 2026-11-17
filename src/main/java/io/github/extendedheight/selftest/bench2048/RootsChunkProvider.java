package io.github.extendedheight.selftest.bench2048;

import java.util.Collections;
import java.util.List;
import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.init.Blocks;
import net.minecraft.util.IProgressUpdate;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.api.gen.ColumnContext;
import io.github.extendedheight.api.gen.DecorationRegion;
import io.github.extendedheight.api.gen.IParallelDecorator;
import io.github.extendedheight.api.gen.ParallelTerrain;
import io.github.extendedheight.api.gen.SectionContext;

/** Генератор мира «корни»: рельеф по секциям (G5), украшение окнами в рабочих потоках (G6) */
public class RootsChunkProvider implements IChunkProvider, IParallelDecorator {

    static final BiomeGenBase BIOME = BiomeGenBase.forest;

    private final World world;
    private final long seed;
    private final HeightRange range;
    private final RootsTerrain terrain;

    public RootsChunkProvider(World world) {
        this.world = world;
        this.seed = world.getSeed();
        this.range = ExtendedHeight.getRange(world);
        this.terrain = new RootsTerrain(seed);
    }

    // ---- рельеф ----

    @Override
    public Chunk provideChunk(int cx, int cz) {
        // G5: тот же путь, что у сервера: колонка из пула потоков или тот же расчёт здесь
        return ParallelTerrain.provideChunk(world, this, cx, cz);
    }

    @Override
    public void generateColumn(ColumnContext ctx) {
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                ctx.setBiome(x, z, BIOME);
            }
        }
    }

    @Override
    public void generateSection(SectionContext ctx) {
        if (terrain.mayContainBlocks(ctx.cx(), ctx.sy(), ctx.cz())) {
            terrain.fillSection(ctx.cx(), ctx.sy(), ctx.cz(), ctx.writer());
        }
    }

    @Override
    public Chunk loadChunk(int cx, int cz) {
        return provideChunk(cx, cz);
    }

    // ---- украшение (G6: в рабочих потоках, окнами 2x2x2 секции) ----

    @Override
    public void populate(IChunkProvider provider, int cx, int cz) {
        // Украшение — в decorate: библиотека зовёт его в рабочих потоках до вставки чанка
    }

    /** Окно: фичи в середине x0..x0+15 × y0..y0+15 × z0..z0+15, деревья дорастают вверх в пределах окна */
    @Override
    public void decorate(DecorationRegion region) {
        Random rand = region.random();
        int x0 = region.originX(), y0 = region.originY(), z0 = region.originZ();
        // Трава и цветы на верхах
        for (int n = 0; n < 8; n++) {
            int x = x0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            int roll = rand.nextInt(10);
            int y = grassTop(region, x, y0, z);
            if (y == Integer.MIN_VALUE) {
                continue;
            }
            if (roll < 6) {
                region.setBlock(x, y + 1, z, Blocks.tallgrass, 1);
            } else if (roll == 6) {
                region.setBlock(x, y + 1, z, Blocks.yellow_flower, 0);
            } else if (roll == 7) {
                region.setBlock(x, y + 1, z, Blocks.red_flower, rand.nextInt(9));
            }
        }
        // Небольшое дерево на плато или мосту
        if (rand.nextInt(4) == 0) {
            tree(region, rand, x0 + 2 + rand.nextInt(12), y0, z0 + 2 + rand.nextInt(12));
        }
        // Светокамень в нишах нижних сторон: редкие источники света
        for (int n = 0; n < 2; n++) {
            int x = x0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            boolean place = rand.nextInt(3) == 0;
            for (int y = y0; y < y0 + 16; y++) {
                if (region.isAir(x, y, z) && region.getBlock(x, y + 1, z) == Blocks.stone) {
                    if (place) {
                        region.setBlock(x, y + 1, z, Blocks.glowstone, 0);
                    }
                    break;
                }
            }
        }
    }

    /** Верхний y травы с воздухом сверху в y0..y0+15 столбика или MIN_VALUE */
    private static int grassTop(DecorationRegion region, int x, int y0, int z) {
        boolean airAbove = region.isAir(x, y0 + 16, z);
        for (int y = y0 + 15; y >= y0; y--) {
            Block b = region.getBlock(x, y, z);
            if (b == Blocks.grass && airAbove) {
                return y;
            }
            airAbove = b == Blocks.air;
        }
        return Integer.MIN_VALUE;
    }

    private void tree(DecorationRegion region, Random rand, int x, int y0, int z) {
        int height = 4 + rand.nextInt(2);
        int y = grassTop(region, x, y0, z);
        if (y == Integer.MIN_VALUE || y + height + 2 > range.maxY) {
            return;
        }
        for (int dy = 1; dy <= height + 1; dy++) {
            if (!region.isAir(x, y + dy, z)) {
                return;
            }
        }
        // Листва: два слоя радиуса 2 и два радиуса 1, в пределах окна (ствол в 2..13)
        for (int dy = height - 2; dy <= height + 1; dy++) {
            int r = dy < height ? 2 : 1;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.abs(dx) == r && Math.abs(dz) == r && (dy == height + 1 || rand.nextInt(2) == 0)) {
                        continue;
                    }
                    if (region.isAir(x + dx, y + dy, z + dz)) {
                        region.setBlock(x + dx, y + dy, z + dz, Blocks.leaves, 0);
                    }
                }
            }
        }
        region.setBlock(x, y, z, Blocks.dirt, 0);
        for (int dy = 1; dy <= height; dy++) {
            region.setBlock(x, y + dy, z, Blocks.log, 0);
        }
    }

    // ---- остальное IChunkProvider ----

    @Override
    public boolean chunkExists(int x, int z) {
        return true;
    }

    @Override
    public boolean saveChunks(boolean all, IProgressUpdate progress) {
        return true;
    }

    @Override
    public boolean unloadQueuedChunks() {
        return false;
    }

    @Override
    public boolean canSave() {
        return true;
    }

    @Override
    public String makeString() {
        return "ExtendedHeightRootsBench";
    }

    @Override
    @SuppressWarnings("rawtypes")
    public List getPossibleCreatures(EnumCreatureType type, int x, int y, int z) {
        return Collections.emptyList();
    }

    @Override
    public ChunkPosition func_147416_a(World world, String structure, int x, int y, int z) {
        return null;
    }

    @Override
    public int getLoadedChunkCount() {
        return 0;
    }

    @Override
    public void recreateStructures(int x, int z) {}

    @Override
    public void saveExtraData() {}
}

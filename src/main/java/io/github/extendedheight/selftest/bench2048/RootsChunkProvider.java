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
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.api.gen.ColumnContext;
import io.github.extendedheight.api.gen.IParallelTerrain;
import io.github.extendedheight.api.gen.ParallelTerrain;
import io.github.extendedheight.api.gen.SectionContext;

/** Генератор мира «корни»: рельеф по секциям через SectionWriter, украшение по окнам секций со сдвигом +8 */
public class RootsChunkProvider implements IChunkProvider, IParallelTerrain {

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

    // ---- украшение ----

    @Override
    public void populate(IChunkProvider provider, int cx, int cz) {
        int x0 = cx * 16 + 8, z0 = cz * 16 + 8;
        // Окно задевает чанки cx..cx+1 × cz..cz+1: секции без блоков пропускаются
        ExtendedBlockStorage[][] st = new ExtendedBlockStorage[4][];
        for (int n = 0; n < 4; n++) {
            st[n] = world.getChunkFromChunkCoords(cx + (n & 1), cz + (n >> 1))
                .getBlockStorageArray();
        }
        for (int sy = range.minSection(); sy <= range.maxSection(); sy++) {
            int index = sy - range.minSection();
            if (st[0][index] == null && st[1][index] == null && st[2][index] == null && st[3][index] == null) {
                continue;
            }
            decorateSection(new Random(mixSeed(cx, sy, cz)), x0, sy << 4, z0);
        }
    }

    private long mixSeed(int cx, int sy, int cz) {
        return RootsDensity.mix(seed ^ cx * 341873128712L ^ sy * 0x632BE59BD9B4E019L ^ cz * 132897987541L);
    }

    /** Украшение окна x0..x0+15 × y0..y0+15 × z0..z0+15; читает и пишет только столбики окна */
    private void decorateSection(Random rand, int x0, int y0, int z0) {
        // Трава и цветы на верхах
        for (int n = 0; n < 8; n++) {
            int x = x0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            int roll = rand.nextInt(10);
            int y = grassTop(x, y0, z);
            if (y == Integer.MIN_VALUE) {
                continue;
            }
            if (roll < 6) {
                world.setBlock(x, y + 1, z, Blocks.tallgrass, 1, 2);
            } else if (roll == 6) {
                world.setBlock(x, y + 1, z, Blocks.yellow_flower, 0, 2);
            } else if (roll == 7) {
                world.setBlock(x, y + 1, z, Blocks.red_flower, rand.nextInt(9), 2);
            }
        }
        // Небольшое дерево на плато или мосту
        if (rand.nextInt(4) == 0) {
            tree(rand, x0 + 2 + rand.nextInt(12), y0, z0 + 2 + rand.nextInt(12));
        }
        // Светокамень в нишах нижних сторон: редкие источники света
        for (int n = 0; n < 2; n++) {
            int x = x0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            boolean place = rand.nextInt(3) == 0;
            for (int y = y0; y < y0 + 16; y++) {
                if (world.isAirBlock(x, y, z) && world.getBlock(x, y + 1, z) == Blocks.stone) {
                    if (place) {
                        world.setBlock(x, y + 1, z, Blocks.glowstone, 0, 2);
                    }
                    break;
                }
            }
        }
    }

    /** Верхний y травы с воздухом сверху в y0..y0+15 столбика или MIN_VALUE */
    private int grassTop(int x, int y0, int z) {
        boolean airAbove = world.isAirBlock(x, y0 + 16, z);
        for (int y = y0 + 15; y >= y0; y--) {
            Block b = world.getBlock(x, y, z);
            if (b == Blocks.grass && airAbove) {
                return y;
            }
            airAbove = b == Blocks.air;
        }
        return Integer.MIN_VALUE;
    }

    private void tree(Random rand, int x, int y0, int z) {
        int height = 4 + rand.nextInt(2);
        int y = grassTop(x, y0, z);
        if (y == Integer.MIN_VALUE || y + height + 2 > range.maxY) {
            return;
        }
        for (int dy = 1; dy <= height + 1; dy++) {
            if (!world.isAirBlock(x, y + dy, z)) {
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
                    if (world.isAirBlock(x + dx, y + dy, z + dz)) {
                        world.setBlock(x + dx, y + dy, z + dz, Blocks.leaves, 0, 2);
                    }
                }
            }
        }
        world.setBlock(x, y, z, Blocks.dirt, 0, 2);
        for (int dy = 1; dy <= height; dy++) {
            world.setBlock(x, y + dy, z, Blocks.log, 0, 2);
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

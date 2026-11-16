package io.github.extendedheight.selftest;

import java.util.Collections;
import java.util.List;
import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.init.Blocks;
import net.minecraft.util.IProgressUpdate;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.gen.ChunkProviderGenerate;

import io.github.extendedheight.api.ExtendedChunkPrimer;
import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.api.gen.SectionWriter;

/** Измерения стенда worldgen: ванильный генератор (4260, 4261) и плотный синтетический (4262) */
public final class BenchWorldProviders {

    /** Структуры ванильного генератора стенда (свойство mapFeatures) */
    static volatile boolean mapFeatures;

    private BenchWorldProviders() {}

    /** Ванильный ChunkProviderGenerate и биомы типа DEFAULT, независимо от типа мира сервера */
    public static class Vanilla extends WorldProvider {

        @Override
        protected void registerWorldChunkManager() {
            worldChunkMgr = new WorldChunkManager(worldObj.getSeed(), WorldType.DEFAULT);
        }

        @Override
        public IChunkProvider createChunkGenerator() {
            return new ChunkProviderGenerate(worldObj, worldObj.getSeed(), mapFeatures);
        }

        @Override
        public String getDimensionName() {
            return "ExtendedHeightBench" + dimensionId;
        }

        @Override
        public boolean canRespawnHere() {
            return false;
        }
    }

    /** Плотный генератор на ExtendedChunkPrimer: все секции заполнены */
    public static class Dense extends WorldProvider {

        @Override
        public IChunkProvider createChunkGenerator() {
            return new DenseGenerator(worldObj);
        }

        @Override
        public String getDimensionName() {
            return "ExtendedHeightBench" + dimensionId;
        }

        @Override
        public boolean canRespawnHere() {
            return false;
        }
    }

    /** Камень с пещерами от дна до поверхности, лава и вода в пещерах ниже 0, острова на 230..260 */
    public static final class DenseGenerator implements IChunkProvider {

        private static final int CELL_XZ = 4, CELL_Y = 8;
        private final World world;
        private final long seed;
        private final HeightRange range;
        /** Свойство primerWriter: рельеф через SectionWriter (G4) */
        private final boolean writerPath;

        DenseGenerator(World world) {
            this.world = world;
            this.seed = world.getSeed();
            this.range = ExtendedHeight.getRange(world);
            this.writerPath = Boolean.parseBoolean(SelfTest.property("primerWriter", "false"));
        }

        // ---- шум ----

        private static long mix(long z) {
            z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
            z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
            return z ^ (z >>> 31);
        }

        /** Значение решётки в [0, 1) */
        private static double lattice(long seed, int x, int y, int z) {
            long h = mix(seed ^ x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ z * 0x165667B19E3779F9L);
            return (h >>> 11) * 0x1.0p-53;
        }

        private static double smooth(double t) {
            return t * t * (3 - 2 * t);
        }

        /** Двумерный шум значений с шагом решётки scale */
        private static double noise2(long seed, int x, int z, int scale) {
            int gx = Math.floorDiv(x, scale), gz = Math.floorDiv(z, scale);
            double fx = smooth((x - gx * scale) / (double) scale), fz = smooth((z - gz * scale) / (double) scale);
            double a = lattice(seed, gx, 0, gz), b = lattice(seed, gx + 1, 0, gz);
            double c = lattice(seed, gx, 0, gz + 1), d = lattice(seed, gx + 1, 0, gz + 1);
            return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fz;
        }

        private int surface(int x, int z) {
            return 64 + (int) ((noise2(seed, x, z, 32) - 0.5) * 40);
        }

        // ---- рельеф ----

        @Override
        public Chunk provideChunk(int cx, int cz) {
            ExtendedChunkPrimer primer = new ExtendedChunkPrimer(world);
            int minY = range.minY, maxY = range.maxY;
            int ny = (maxY - minY + 1) / CELL_Y + 1;
            // Пещерный шум в узлах решётки 4x8x4, трилинейная интерполяция между ними
            double[] cave = new double[5 * 5 * ny];
            long caveSeed = seed * 31 + 7;
            for (int i = 0; i < 5; i++) {
                for (int k = 0; k < 5; k++) {
                    for (int j = 0; j < ny; j++) {
                        cave[(i * 5 + k) * ny + j] = lattice(caveSeed, cx * 4 + i, j, cz * 4 + k);
                    }
                }
            }
            long islandSeed = seed * 17 + 3;
            // G4 A/B: те же блоки через SectionWriter вместо setBlock
            SectionWriter[] ws = writerPath ? new SectionWriter[range.sectionCount()] : null;
            for (int lx = 0; lx < 16; lx++) {
                for (int lz = 0; lz < 16; lz++) {
                    int x = cx * 16 + lx, z = cz * 16 + lz;
                    int h = surface(x, z);
                    for (int y = minY; y < h; y++) {
                        Block block;
                        if (y == minY) {
                            block = Blocks.bedrock;
                        } else if (caveValue(cave, ny, lx, y - minY, lz) > 0.62) {
                            block = y < -128 ? Blocks.lava : y < 0 ? Blocks.water : Blocks.air;
                        } else {
                            block = y == h - 1 ? Blocks.grass : y >= h - 4 ? Blocks.dirt : Blocks.stone;
                        }
                        if (block != Blocks.air) {
                            put(primer, ws, lx, y, lz, block);
                        }
                    }
                    double island = noise2(islandSeed, x, z, 24);
                    if (island > 0.62) {
                        int bottom = 245 - (int) ((island - 0.62) * 60);
                        int top = Math.min(maxY, 245 + (int) ((island - 0.62) * 40));
                        for (int y = bottom; y <= top; y++) {
                            put(primer, ws, lx, y, lz, y == top ? Blocks.grass : Blocks.stone);
                        }
                    }
                    primer.setBiome(lx, lz, BiomeGenBase.plains);
                }
            }
            return primer.toChunk(world, cx, cz);
        }

        /** Блок через setBlock или через писатель своей секции (y внутри диапазона) */
        private void put(ExtendedChunkPrimer primer, SectionWriter[] ws, int lx, int y, int lz, Block block) {
            if (ws == null) {
                primer.setBlock(lx, y, lz, block);
                return;
            }
            int i = (y >> 4) - range.minSection();
            SectionWriter w = ws[i];
            if (w == null) {
                w = ws[i] = primer.section(y >> 4);
            }
            w.set(lx, y & 15, lz, block, 0);
        }

        private static double caveValue(double[] cave, int ny, int lx, int dy, int lz) {
            int i = lx / CELL_XZ, k = lz / CELL_XZ, j = dy / CELL_Y;
            double fx = (lx % CELL_XZ) / (double) CELL_XZ, fz = (lz % CELL_XZ) / (double) CELL_XZ;
            double fy = (dy % CELL_Y) / (double) CELL_Y;
            double v000 = cave[(i * 5 + k) * ny + j], v001 = cave[(i * 5 + k) * ny + j + 1];
            double v100 = cave[((i + 1) * 5 + k) * ny + j], v101 = cave[((i + 1) * 5 + k) * ny + j + 1];
            double v010 = cave[(i * 5 + k + 1) * ny + j], v011 = cave[(i * 5 + k + 1) * ny + j + 1];
            double v110 = cave[((i + 1) * 5 + k + 1) * ny + j], v111 = cave[((i + 1) * 5 + k + 1) * ny + j + 1];
            double a = v000 + (v100 - v000) * fx, b = v010 + (v110 - v010) * fx;
            double c = v001 + (v101 - v001) * fx, d = v011 + (v111 - v011) * fx;
            double lo = a + (b - a) * fz, hi = c + (d - c) * fz;
            return lo + (hi - lo) * fy;
        }

        // ---- populate ----

        @Override
        public void populate(IChunkProvider provider, int cx, int cz) {
            Random rand = new Random(seed ^ cx * 341873128712L ^ cz * 132897987541L);
            int x0 = cx * 16 + 8, z0 = cz * 16 + 8;
            for (int s = 0; s < range.sectionCount(); s++) {
                int y0 = range.minY + (s << 4);
                // Руды: две жилы по 8 шагов, только в камне
                for (int vein = 0; vein < 2; vein++) {
                    int x = x0 + rand.nextInt(16), y = y0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
                    Block ore = y < 0 ? Blocks.redstone_ore : Blocks.iron_ore;
                    for (int step = 0; step < 8; step++) {
                        if (inWindow(x, z, x0, z0) && world.getBlock(x, y, z) == Blocks.stone) {
                            world.setBlock(x, y, z, ore, 0, 2);
                        }
                        x += rand.nextInt(3) - 1;
                        y += rand.nextInt(3) - 1;
                        z += rand.nextInt(3) - 1;
                    }
                }
                // Глоустоун на потолках пещер ниже 0
                if (y0 < 0) {
                    for (int n = 0; n < 2; n++) {
                        int x = x0 + rand.nextInt(16), y = y0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
                        if (world.isAirBlock(x, y, z) && world.getBlock(x, y + 1, z) == Blocks.stone) {
                            world.setBlock(x, y, z, Blocks.glowstone, 0, 2);
                        }
                    }
                }
            }
            for (int n = 0; n < 3; n++) {
                tree(x0 + 2 + rand.nextInt(12), z0 + 2 + rand.nextInt(12));
            }
            wakeFluids(x0, z0);
        }

        private static boolean inWindow(int x, int z, int x0, int z0) {
            return x >= x0 && x < x0 + 16 && z >= z0 && z < z0 + 16;
        }

        private void tree(int x, int z) {
            int y = world.getHeightValue(x, z);
            if (world.getBlock(x, y - 1, z) != Blocks.grass) {
                return;
            }
            for (int dy = 3; dy <= 5; dy++) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        if (world.isAirBlock(x + dx, y + dy, z + dz)) {
                            world.setBlock(x + dx, y + dy, z + dz, Blocks.leaves, 0, 2);
                        }
                    }
                }
            }
            for (int dy = 0; dy < 5; dy++) {
                world.setBlock(x, y + dy, z, Blocks.log, 0, 2);
            }
        }

        /** Как wakeFluids Reverworld: жидкость рядом с воздухом получает уведомление соседа */
        private void wakeFluids(int x0, int z0) {
            for (int x = x0; x < x0 + 16; x++) {
                for (int z = z0; z < z0 + 16; z++) {
                    for (int y = range.minY; y < 0; y++) {
                        Block block = world.getBlock(x, y, z);
                        if ((block == Blocks.water || block == Blocks.lava)
                            && (world.isAirBlock(x, y - 1, z) || world.isAirBlock(x + 1, y, z)
                                || world.isAirBlock(x - 1, y, z)
                                || world.isAirBlock(x, y, z + 1)
                                || world.isAirBlock(x, y, z - 1))) {
                            world.notifyBlockOfNeighborChange(x, y, z, Blocks.air);
                        }
                    }
                }
            }
        }

        // ---- остальное IChunkProvider ----

        @Override
        public boolean chunkExists(int x, int z) {
            return true;
        }

        @Override
        public Chunk loadChunk(int x, int z) {
            return provideChunk(x, z);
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
            return "ExtendedHeightDenseBench";
        }

        @Override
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
}

package io.github.extendedheight.selftest.bench2048;

import java.util.Collections;
import java.util.List;
import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.IProgressUpdate;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;

import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.api.gen.CubeContext;
import io.github.extendedheight.api.gen.CubeHint;
import io.github.extendedheight.api.gen.CubeRegion;
import io.github.extendedheight.api.gen.CubicColumnContext;
import io.github.extendedheight.api.gen.DecorationRegion;
import io.github.extendedheight.api.gen.ICubicGenerator;

/** Мир «корни∞» (4264): рельеф и украшение «корней» по кубам, без пределов вниз; выше y = 1024 — воздух */
public class RootsCubicGenerator implements IChunkProvider, ICubicGenerator {

    /** C6: мобы по биому (сценарий спавна); по умолчанию нет, как в «корнях 2048» */
    public static volatile boolean spawnMobs;
    /** Первый пустой куб сверху: y = 1024 */
    public static final int TOP_CUBE_EXCL = 1024 >> 4;

    private final World world;
    private final RootsTerrain terrain;

    public RootsCubicGenerator(World world) {
        this.world = world;
        this.terrain = new RootsTerrain(world.getSeed());
    }

    // ---- кубы ----

    @Override
    public void generateColumn(CubicColumnContext ctx) {
        // Биом столбика — зона клетки 4×4, как у «корней»
        for (int n = 0; n < 16; n++) {
            int gx = (ctx.cx() << 2) + (n >> 2), gz = (ctx.cz() << 2) + (n & 3);
            BiomeGenBase b = RootsDecorator.BIOMES[terrain.columnZone(gx, gz)];
            for (int x = (n >> 2) << 2; x < ((n >> 2) << 2) + 4; x++) {
                for (int z = (n & 3) << 2; z < ((n & 3) << 2) + 4; z++) {
                    ctx.setBiome(x, z, b);
                }
            }
        }
        // Выше 1024 пусто: кубы там не генерируются, небо над несгенерированным — с 1023
        ctx.setEmptyAbove(TOP_CUBE_EXCL << 4);
        for (int i = 0; i < 256; i++) {
            ctx.setSurfaceHint(i & 15, i >> 4, (TOP_CUBE_EXCL << 4) - 1);
        }
    }

    @Override
    public CubeHint hint(long seed, int cx, int cy, int cz) {
        return cy >= TOP_CUBE_EXCL ? CubeHint.AIR : CubeHint.UNKNOWN;
    }

    @Override
    public void generateCube(CubeContext ctx) {
        if (ctx.cy() < TOP_CUBE_EXCL) {
            terrain.fillSection(ctx.cx(), ctx.cy(), ctx.cz(), ctx.writer());
        }
    }

    /** Украшение «корней» окнами 2×2×2 куба: тот же RootsDecorator через переходник окна */
    @Override
    public void decorate(CubeRegion region) {
        RootsDecorator.decorate(new Window(region));
    }

    /** Окно кубов как окно секций: у кубического мира нет диапазона высот */
    private static final class Window implements DecorationRegion {

        private final CubeRegion r;

        Window(CubeRegion r) {
            this.r = r;
        }

        @Override
        public long seed() {
            return r.seed();
        }

        @Override
        public int cx() {
            return r.cx();
        }

        @Override
        public int sy() {
            return r.cy();
        }

        @Override
        public int cz() {
            return r.cz();
        }

        @Override
        public HeightRange range() {
            throw new UnsupportedOperationException("a cubic world has no height range");
        }

        @Override
        public Random random() {
            return r.random();
        }

        @Override
        public boolean contains(int x, int y, int z) {
            return r.contains(x, y, z);
        }

        @Override
        public Block getBlock(int x, int y, int z) {
            return r.getBlock(x, y, z);
        }

        @Override
        public int getMeta(int x, int y, int z) {
            return r.getMeta(x, y, z);
        }

        @Override
        public boolean isAir(int x, int y, int z) {
            return r.isAir(x, y, z);
        }

        @Override
        public boolean setBlock(int x, int y, int z, Block block, int meta) {
            return r.setBlock(x, y, z, block, meta);
        }

        @Override
        public BiomeGenBase getBiome(int x, int z) {
            return r.getBiome(x, z);
        }

        @Override
        public boolean addTileEntity(NBTTagCompound tag) {
            return r.addTileEntity(tag);
        }

        @Override
        public boolean spawnEntity(NBTTagCompound tag) {
            return r.spawnEntity(tag);
        }
    }

    // ---- IChunkProvider: в кубическом мире колонки создаёт библиотека ----

    @Override
    public Chunk provideChunk(int cx, int cz) {
        return world.getChunkFromChunkCoords(cx, cz);
    }

    @Override
    public Chunk loadChunk(int cx, int cz) {
        return provideChunk(cx, cz);
    }

    @Override
    public void populate(IChunkProvider provider, int cx, int cz) {}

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
        return "ExtendedHeightRootsCubic";
    }

    @Override
    @SuppressWarnings("rawtypes")
    public List getPossibleCreatures(EnumCreatureType type, int x, int y, int z) {
        // C6: мобы стенда — по биому, только если включены (сценарий спавна); иначе пусто, как у «корней 2048»
        return spawnMobs ? world.getBiomeGenForCoords(x, z)
            .getSpawnableList(type) : Collections.emptyList();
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

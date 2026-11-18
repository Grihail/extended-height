package io.github.extendedheight.selftest.bench2048;

import java.util.Collections;
import java.util.List;

import net.minecraft.entity.EnumCreatureType;
import net.minecraft.util.IProgressUpdate;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;

import io.github.extendedheight.api.gen.CubeContext;
import io.github.extendedheight.api.gen.CubeHint;
import io.github.extendedheight.api.gen.CubicColumnContext;
import io.github.extendedheight.api.gen.ICubicGenerator;

/** Мир «корни∞» (4264): рельеф «корней» по кубам, без пределов вниз; выше y = 1024 — воздух; только рельеф (C2) */
public class RootsCubicGenerator implements IChunkProvider, ICubicGenerator {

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

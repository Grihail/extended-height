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

import io.github.extendedheight.api.gen.ColumnContext;
import io.github.extendedheight.api.gen.DecorationRegion;
import io.github.extendedheight.api.gen.IParallelDecorator;
import io.github.extendedheight.api.gen.ParallelTerrain;
import io.github.extendedheight.api.gen.SectionContext;

/** Генератор мира «корни»: рельеф по секциям (G5), украшение окнами в рабочих потоках (G6) */
public class RootsChunkProvider implements IChunkProvider, IParallelDecorator {

    private final World world;
    private final long seed;
    private final RootsTerrain terrain;

    public RootsChunkProvider(World world) {
        this.world = world;
        this.seed = world.getSeed();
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
        // Биом столбца — зона клетки 4×4; сдвиг по высоте даёт IBiomeAtProvider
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

    /** Окно: руды, озёра, деревья и растения по зонам — в RootsDecorator */
    @Override
    public void decorate(DecorationRegion region) {
        RootsDecorator.decorate(region);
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

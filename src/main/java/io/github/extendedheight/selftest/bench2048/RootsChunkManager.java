package io.github.extendedheight.selftest.bench2048;

import java.util.List;
import java.util.Random;

import net.minecraft.world.ChunkPosition;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;

/** Биомы столбцов мира «корни» для ванильных запросов: те же зоны, что пишет генератор, без GenLayer и кэша */
public final class RootsChunkManager extends WorldChunkManager {

    private final RootsZones zones;

    /** На клиенте сид 0: биомы загруженных чанков всё равно приходят с сервера */
    public RootsChunkManager(long seed) {
        this.zones = new RootsZones(seed);
    }

    @Override
    public BiomeGenBase getBiomeGenAt(int x, int z) {
        return RootsDecorator.BIOMES[zones.column(x >> 2, z >> 2)];
    }

    @Override
    public float[] getRainfall(float[] out, int x, int z, int w, int h) {
        if (out == null || out.length < w * h) {
            out = new float[w * h];
        }
        for (int i = 0; i < w * h; i++) {
            float r = getBiomeGenAt(x + i % w, z + i / w).getIntRainfall() / 65536.0F;
            out[i] = Math.min(r, 1.0F);
        }
        return out;
    }

    /** Клетки 4×4: x, z — в клетках */
    @Override
    public BiomeGenBase[] getBiomesForGeneration(BiomeGenBase[] out, int x, int z, int w, int h) {
        if (out == null || out.length < w * h) {
            out = new BiomeGenBase[w * h];
        }
        for (int i = 0; i < w * h; i++) {
            out[i] = RootsDecorator.BIOMES[zones.column(x + i % w, z + i / w)];
        }
        return out;
    }

    @Override
    public BiomeGenBase[] loadBlockGeneratorData(BiomeGenBase[] out, int x, int z, int w, int h) {
        return getBiomeGenAt(out, x, z, w, h, false);
    }

    @Override
    public BiomeGenBase[] getBiomeGenAt(BiomeGenBase[] out, int x, int z, int w, int h, boolean cache) {
        if (out == null || out.length < w * h) {
            out = new BiomeGenBase[w * h];
        }
        for (int i = 0; i < w * h; i++) {
            out[i] = getBiomeGenAt(x + i % w, z + i / w);
        }
        return out;
    }

    @Override
    @SuppressWarnings("rawtypes")
    public boolean areBiomesViable(int x, int z, int radius, List allowed) {
        for (int cx = (x - radius) >> 2; cx <= (x + radius) >> 2; cx++) {
            for (int cz = (z - radius) >> 2; cz <= (z + radius) >> 2; cz++) {
                if (!allowed.contains(RootsDecorator.BIOMES[zones.column(cx, cz)])) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    @SuppressWarnings("rawtypes")
    public ChunkPosition findBiomePosition(int x, int z, int range, List biomes, Random rand) {
        // Как ванильный поиск: случайная из подходящих клеток в квадрате
        ChunkPosition found = null;
        int matches = 0;
        for (int cx = (x - range) >> 2; cx <= (x + range) >> 2; cx++) {
            for (int cz = (z - range) >> 2; cz <= (z + range) >> 2; cz++) {
                if (biomes.contains(RootsDecorator.BIOMES[zones.column(cx, cz)])
                    && (found == null || rand.nextInt(matches + 1) == 0)) {
                    found = new ChunkPosition((cx << 2) + 2, 0, (cz << 2) + 2);
                    matches++;
                }
            }
        }
        return found;
    }

    @Override
    public void cleanupCache() {}
}

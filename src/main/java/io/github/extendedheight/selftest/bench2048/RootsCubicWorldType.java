package io.github.extendedheight.selftest.bench2048;

import net.minecraft.world.World;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;
import net.minecraft.world.chunk.IChunkProvider;

import io.github.extendedheight.api.IBiomeAtProvider;
import io.github.extendedheight.api.IVoidEffectsProvider;
import io.github.extendedheight.api.VoidEffects;
import io.github.extendedheight.api.gen.CubicWorlds;

/** C5: тип мира «Корни ∞» (level-type ehbenchcubic) — кубический мир «корней»: выше 1024 воздух, вниз без конца */
public final class RootsCubicWorldType extends WorldType implements IVoidEffectsProvider, IBiomeAtProvider {

    public static final String NAME = "ehbenchcubic";

    private static RootsCubicWorldType instance;

    private RootsCubicWorldType() {
        super(NAME);
    }

    /** Создаёт тип один раз и просит кубический режим для верхнего мира таких миров */
    public static synchronized RootsCubicWorldType register() {
        if (instance == null) {
            instance = new RootsCubicWorldType();
            CubicWorlds.registerCubic(instance);
        }
        return instance;
    }

    public static RootsCubicWorldType instance() {
        return instance;
    }

    @Override
    public WorldChunkManager getChunkManager(World world) {
        return new RootsChunkManager(world.getSeed());
    }

    @Override
    public IChunkProvider getChunkGenerator(World world, String generatorOptions) {
        return new RootsCubicGenerator(world);
    }

    @Override
    public double getHorizon(World world) {
        // Без тёмного «низа неба»: мир без дна
        return -1.0e9;
    }

    @Override
    public boolean hasVoidParticles(boolean flag) {
        return false;
    }

    @Override
    public VoidEffects getVoidEffects(World world) {
        return VoidEffects.none();
    }

    @Override
    public BiomeGenBase getBiome(World world, int x, int y, int z, BiomeGenBase columnBiome) {
        return RootsDecorator.biomeAt(columnBiome, x, y, z);
    }
}

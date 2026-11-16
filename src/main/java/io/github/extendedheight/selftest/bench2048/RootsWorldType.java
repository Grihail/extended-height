package io.github.extendedheight.selftest.bench2048;

import net.minecraft.world.World;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.WorldChunkManager;
import net.minecraft.world.biome.WorldChunkManagerHell;
import net.minecraft.world.chunk.IChunkProvider;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.IVoidEffectsProvider;
import io.github.extendedheight.api.VoidEffects;

/** Тип мира стенда «корни» (level-type ehbench2048): сеть каменных корней на всю высоту */
public final class RootsWorldType extends WorldType implements IVoidEffectsProvider {

    public static final String NAME = "ehbench2048";

    private static RootsWorldType instance;

    private RootsWorldType() {
        super(NAME);
    }

    /** Создаёт тип один раз и запрашивает диапазон; повторный вызов возвращает тот же тип (диапазон первого) */
    public static synchronized RootsWorldType register(int minY, int maxY) {
        if (instance == null) {
            instance = new RootsWorldType();
            ExtendedHeight.register(instance, minY, maxY);
        }
        return instance;
    }

    /** Тип, если уже зарегистрирован, иначе null */
    public static RootsWorldType instance() {
        return instance;
    }

    @Override
    public WorldChunkManager getChunkManager(World world) {
        return new WorldChunkManagerHell(RootsChunkProvider.BIOME, 0.5F);
    }

    @Override
    public IChunkProvider getChunkGenerator(World world, String generatorOptions) {
        return new RootsChunkProvider(world);
    }

    @Override
    public double getHorizon(World world) {
        // Без тёмного «низа неба» ниже y 63: мир на всю высоту
        return ExtendedHeight.getMinY(world);
    }

    @Override
    public VoidEffects getVoidEffects(World world) {
        // Рельеф до самого дна: затемнение и частицы пустоты не нужны
        return VoidEffects.none();
    }
}

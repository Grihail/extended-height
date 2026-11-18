package io.github.extendedheight.selftest.bench2048;

import net.minecraft.world.chunk.IChunkProvider;

/** Измерение стенда «корни∞» (4264): кубический мир с рельефом «корней» */
public class RootsCubicWorldProvider extends RootsWorldProvider {

    @Override
    public IChunkProvider createChunkGenerator() {
        return new RootsCubicGenerator(worldObj);
    }

    @Override
    public double getHorizon() {
        return 0;
    }
}

package io.github.extendedheight.selftest.bench2048;

import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.IChunkProvider;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.IBiomeAtProvider;
import io.github.extendedheight.api.IVoidEffectsProvider;
import io.github.extendedheight.api.VoidEffects;

/** Измерение стенда «корни» (4263): генератор RootsChunkProvider, бледный серо-голубой туман */
public class RootsWorldProvider extends WorldProvider implements IVoidEffectsProvider, IBiomeAtProvider {

    @Override
    protected void registerWorldChunkManager() {
        // Биомы зон «корней»; на клиенте сид 0, но биомы чанков приходят с сервера
        worldChunkMgr = new RootsChunkManager(worldObj.getSeed());
    }

    @Override
    public IChunkProvider createChunkGenerator() {
        return new RootsChunkProvider(worldObj);
    }

    @Override
    public String getDimensionName() {
        return "ExtendedHeightBench" + dimensionId;
    }

    @Override
    public boolean canRespawnHere() {
        return false;
    }

    @Override
    public boolean canCoordinateBeSpawn(int x, int z) {
        // Спавн где угодно: игрок встанет на верхний твёрдый блок столбика
        return true;
    }

    @Override
    public double getHorizon() {
        return ExtendedHeight.getMinY(worldObj);
    }

    @Override
    @SideOnly(Side.CLIENT)
    public Vec3 getFogColor(float celestialAngle, float partialTicks) {
        // Как у ванили, но базовый цвет серо-голубой
        float light = MathHelper
            .clamp_float(MathHelper.cos(celestialAngle * (float) Math.PI * 2.0F) * 2.0F + 0.5F, 0.0F, 1.0F);
        float k = light * 0.92F + 0.08F;
        return Vec3.createVectorHelper(0.70F * k, 0.77F * k, 0.84F * k);
    }

    @Override
    public VoidEffects getVoidEffects(World world) {
        return VoidEffects.none();
    }

    @Override
    public BiomeGenBase getBiome(World world, int x, int y, int z, BiomeGenBase columnBiome) {
        // Полосы климата по высоте: без сида и шума сида, клиент считает сам
        return RootsDecorator.biomeAt(columnBiome, x, y, z);
    }
}

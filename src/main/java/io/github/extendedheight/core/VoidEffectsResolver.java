package io.github.extendedheight.core;

import net.minecraft.world.World;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.api.IVoidEffectsProvider;
import io.github.extendedheight.api.VoidEffects;

/** Действующие эффекты пустоты: выбор мира или встроенные, ослабленные конфигом игрока */
public final class VoidEffectsResolver {

    /** Количество частиц в расширенных мирах без своего выбора, относительно ванили */
    public static final float BUILT_IN_INTENSITY = 0.5F;

    private VoidEffectsResolver() {}

    /** @return null для ванильных миров (работает ванильный код) */
    public static VoidEffects effective(World world) {
        HeightRange range = ExtendedHeight.getRange(world);
        // C5: кубический мир (диапазон окна ванильный) — тоже эффекты мира
        if (range.isVanilla() && !YBounds.isCubic(world)) {
            return null;
        }
        VoidEffects chosen = worldChoice(world);
        boolean builtIn = chosen == null;
        if (builtIn) {
            boolean vanillaFog = isVanillaOverworld(world) && EhConfig.vanillaWorldVoidFog;
            chosen = VoidEffects.of(vanillaFog, EhConfig.voidParticlesFollowMinY ? range.minY : 0, BUILT_IN_INTENSITY);
        }
        boolean fog;
        switch (EhConfig.voidFog) {
            case OFF:
                fog = false;
                break;
            case ON:
                fog = builtIn || chosen.fog;
                break;
            default:
                fog = chosen.fog;
        }
        float intensity = chosen.particleIntensity * (float) EhConfig.voidParticleIntensity;
        return VoidEffects.of(fog, chosen.particleBaseY, Math.max(0.0F, Math.min(1.0F, intensity)));
    }

    /** y отсчёта затемнения: 0 в верхнем мире ванильного типа при vanillaWorldVoidFog, иначе minY */
    public static int fogBaseY(World world) {
        return isVanillaOverworld(world) && EhConfig.vanillaWorldVoidFog && worldChoice(world) == null ? 0
            : ExtendedHeight.getMinY(world);
    }

    private static boolean isVanillaOverworld(World world) {
        return world.provider.dimensionId == 0 && EhConfig.isVanillaWorldType(
            world.getWorldInfo()
                .getTerrainType());
    }

    /** Выбор регистрации по измерению, иначе провайдера мира, иначе типа мира (только измерение 0), иначе null */
    public static VoidEffects worldChoice(World world) {
        IVoidEffectsProvider byDim = DimProviders.voidEffects(world.provider.dimensionId);
        if (byDim != null) {
            return byDim.getVoidEffects(world);
        }
        if (world.provider instanceof IVoidEffectsProvider) {
            VoidEffects v = ((IVoidEffectsProvider) world.provider).getVoidEffects(world);
            if (v != null) {
                return v;
            }
        }
        if (world.provider.dimensionId == 0 && world.getWorldInfo()
            .getTerrainType() instanceof IVoidEffectsProvider) {
            return ((IVoidEffectsProvider) world.getWorldInfo()
                .getTerrainType()).getVoidEffects(world);
        }
        return null;
    }
}

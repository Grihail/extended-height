package io.github.extendedheight.client;

import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.util.MathHelper;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** Небо за обрезанным окном рендера ландшафтом уходит в цвет тумана: 0 — ванильное небо, 1 — целиком туман */
public final class SkyFog {

    /** Пересчёт границ ландшафта не чаще, нс */
    private static final long SCAN_PERIOD_NS = 250_000_000L;
    /** Время сглаживания доли, с */
    private static final double SMOOTH_SECONDS = 0.4;

    private static WorldClient world;
    private static long lastScan;
    private static long lastFrame;
    private static int topY = Integer.MIN_VALUE;
    private static int bottomY = Integer.MAX_VALUE;
    private static double up, down;
    private static double skyLight = 1.0;
    /** Время сглаживания небесного света у глаза, с */
    private static final double LIGHT_SMOOTH_SECONDS = 1.0;
    private static boolean fresh;

    private SkyFog() {}

    /** Раз в кадр перед небом: границы ландшафта вокруг камеры и сглаженные доли тумана сверху и снизу */
    public static void update(WorldClient w, double camX, double camY, double camZ, int renderDistance) {
        long now = System.nanoTime();
        if (w != world) {
            world = w;
            lastScan = 0;
            fresh = true;
        }
        if (now - lastScan > SCAN_PERIOD_NS) {
            lastScan = now;
            Object cubic = ((ICubicWorld) w).eh$cubic();
            if (cubic != null) {
                // C5: верх и низ ландшафта — по пришедшим кубам и верху неба колонок
                int[] s = CubicHooks.clientTerrainSpan(
                    cubic,
                    MathHelper.floor_double(camX) >> 4,
                    MathHelper.floor_double(camY) >> 4,
                    MathHelper.floor_double(camZ) >> 4,
                    renderDistance);
                topY = s[0];
                bottomY = s[1];
            } else {
                scan(w, MathHelper.floor_double(camX) >> 4, MathHelper.floor_double(camZ) >> 4, renderDistance);
            }
        }
        float end = renderDistance * 16.0F;
        float start = end * 0.75F;
        // Доля по высоте: 0, пока край ландшафта ближе начала тумана, 1 — дальше его конца
        double targetUp = clamp((topY - camY - start) / (end - start));
        double targetDown = clamp((camY - bottomY - start) / (end - start));
        // Небесный свет у глаза: 0 — глубоко под ландшафтом, 1 — открытое небо
        double targetLight = w.provider.hasNoSky ? 1.0
            : w.getSavedLightValue(
                EnumSkyBlock.Sky,
                MathHelper.floor_double(camX),
                MathHelper.floor_double(camY),
                MathHelper.floor_double(camZ)) / 15.0;
        if (fresh) {
            up = targetUp;
            down = targetDown;
            skyLight = targetLight;
            fresh = false;
        } else {
            double dt = Math.min(1.0, (now - lastFrame) / 1e9);
            double k = 1.0 - Math.exp(-dt / SMOOTH_SECONDS);
            up += (targetUp - up) * k;
            down += (targetDown - down) * k;
            skyLight += (targetLight - skyLight) * (1.0 - Math.exp(-dt / LIGHT_SMOOTH_SECONDS));
        }
        lastFrame = now;
    }

    /** Сглаженный небесный свет у глаза, 0..1 */
    public static float skyLight() {
        return (float) skyLight;
    }

    /** Доля тумана неба над горизонтом */
    public static float up() {
        return (float) up;
    }

    /** Доля тумана неба под горизонтом */
    public static float down() {
        return (float) down;
    }

    /** Конец линейного тумана неба: при доле 1 всё небо дальше блока уходит в цвет тумана */
    public static float fogEnd(float vanillaEnd, float share) {
        return vanillaEnd + (1.0F - vanillaEnd) * share;
    }

    /** Высшая и низшая непустые секции в загруженных чанках в пределах дальности */
    private static void scan(WorldClient w, int cx, int cz, int radius) {
        int top = Integer.MIN_VALUE, bottom = Integer.MAX_VALUE;
        for (int x = cx - radius; x <= cx + radius; x++) {
            for (int z = cz - radius; z <= cz + radius; z++) {
                Chunk chunk = w.getChunkFromChunkCoords(x, z);
                if (chunk == null || chunk.isEmpty()) {
                    continue;
                }
                for (ExtendedBlockStorage s : chunk.getBlockStorageArray()) {
                    if (s == null || s.isEmpty()) {
                        continue;
                    }
                    int y = s.getYLocation();
                    top = Math.max(top, y + 16);
                    bottom = Math.min(bottom, y);
                }
            }
        }
        topY = top;
        bottomY = bottom;
    }

    private static double clamp(double v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }
}

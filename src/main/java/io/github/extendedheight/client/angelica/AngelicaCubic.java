package io.github.extendedheight.client.angelica;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.world.World;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager;
import org.embeddedt.embeddium.impl.render.chunk.map.ChunkTrackerHolder;
import org.embeddedt.embeddium.impl.render.viewport.Viewport;

import com.gtnewhorizons.angelica.config.AngelicaConfig;
import com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer;

import io.github.extendedheight.client.RenderStats;
import io.github.extendedheight.core.ICubicSections;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.ClientCubicWorld;
import io.github.extendedheight.core.cubic.Cube;
import io.github.extendedheight.core.cubic.CubeRenderTracker;
import io.github.extendedheight.core.cubic.CubicColumn;
import io.github.extendedheight.core.cubic.CubicHooks;

/** Angelica в кубическом мире: секции рендера — пришедшие кубы; класс грузится только вместе с Angelica */
public final class AngelicaCubic {

    private AngelicaCubic() {}

    /** Кубический мир клиента или null */
    public static ClientCubicWorld cubic(World w) {
        Object c = w == null ? null : ((ICubicWorld) w).eh$cubic();
        return c instanceof ClientCubicWorld ? (ClientCubicWorld) c : null;
    }

    /** Хранилище пришедшего куба или null */
    public static ExtendedBlockStorage storage(ClientCubicWorld cw, int cx, int cy, int cz) {
        Cube c = cw.peekCube(cx, cy, cz);
        return c == null ? null : c.storage();
    }

    /** Куб не пришёл, пуст или без хранилища — геометрии нет */
    public static boolean visuallyEmpty(ClientCubicWorld cw, int cx, int cy, int cz) {
        ExtendedBlockStorage s = storage(cw, cx, cy, cz);
        return s == null || s.isEmpty();
    }

    /** Источник копии секции: хранилище куба; куб без хранилища или непришедший — воздух со светом неба колонки */
    public static ExtendedBlockStorage cloneSource(ClientCubicWorld cw, int cx, int cy, int cz) {
        CubicColumn col = cw.peekColumn(cx, cz);
        if (col == null) {
            return null;
        }
        Cube c = col.get(cy);
        if (c != null && c.storage() != null) {
            return c.storage();
        }
        // Копия у Angelica своя, поэтому новый объект: общий куб не меняется
        ExtendedBlockStorage s = new ExtendedBlockStorage(cy << 4, cw.hasSky);
        if (cw.hasSky) {
            byte[] sky = s.getSkylightArray().data;
            boolean[] open = new boolean[256];
            for (int i = 0; i < 256; i++) {
                open[i] = CubicHooks.canSeeSky(col, i & 15, cy << 4, i >> 4);
            }
            for (int i = 0; i < 4096; i++) {
                if (open[i & 255]) {
                    sky[i >> 1] |= (byte) ((i & 1) == 0 ? 0x0F : 0xF0);
                }
            }
        }
        return s;
    }

    /** События кубов в менеджер секций; false — мир не кубический (ванильный путь Angelica) */
    public static boolean processEvents(CeleritasWorldRenderer r) {
        WorldClient w = r.getWorld();
        ClientCubicWorld cw = cubic(w);
        if (cw == null || cw.renderTracker == null) {
            return false;
        }
        // Учёт колонок Angelica в кубическом мире не нужен: его очереди просто очищаются
        ChunkTrackerHolder.get(w)
            .forEachEvent((x, z) -> {}, (x, z) -> {});
        RenderSectionManager rsm = r.getRenderSectionManager();
        if (rsm != null) {
            cw.renderTracker.drain(AngelicaConfig.useVanillaChunkTracking, sink(rsm));
        }
        return true;
    }

    /** Новый менеджер секций (вход в мир, перезагрузка рендера, смена шейдеров): все готовые кубы заново */
    public static void addAll(CeleritasWorldRenderer r) {
        ClientCubicWorld cw = cubic(r.getWorld());
        RenderSectionManager rsm = r.getRenderSectionManager();
        if (cw != null && cw.renderTracker != null && rsm != null) {
            cw.renderTracker.addAll(sink(rsm));
        }
    }

    private static CubeRenderTracker.Sink sink(RenderSectionManager rsm) {
        return new CubeRenderTracker.Sink() {

            @Override
            public void added(int cx, int cy, int cz) {
                rsm.onSectionAdded(cx, cy, cz);
            }

            @Override
            public void removed(int cx, int cy, int cz) {
                rsm.onSectionRemoved(cx, cy, cz);
            }

            @Override
            public void changed(int cx, int cy, int cz) {
                if (rsm instanceof ICubicSections) {
                    ((ICubicSections) rsm).eh$invalidateCube(cx, cy, cz);
                }
            }
        };
    }

    /** Стенд: дыры — пришедшие непустые кубы, видимые графом Celeritas в дальности, без собранной секции */
    public static void countHoles(CeleritasWorldRenderer r, Viewport viewport) {
        if (!RenderStats.trackHoles) {
            return;
        }
        ClientCubicWorld cw = cubic(r.getWorld());
        RenderSectionManager rsm = r.getRenderSectionManager();
        Minecraft mc = Minecraft.getMinecraft();
        EntityLivingBase view = mc.renderViewEntity;
        if (cw == null || rsm == null || view == null) {
            return;
        }
        float far = mc.gameSettings.renderDistanceChunks * 16.0F;
        int holes = 0;
        float nearest = Float.MAX_VALUE;
        for (CubicColumn col : cw.columns()) {
            double dx = (col.cx << 4) + 8 - view.posX, dz = (col.cz << 4) + 8 - view.posZ;
            if (dx * dx + dz * dz > (far + 14) * (far + 14)) {
                continue;
            }
            for (Cube c : col.cubeList()) {
                ExtendedBlockStorage s = c.storage();
                if (s == null || s.isEmpty()) {
                    continue;
                }
                double dy = (c.cy << 4) + 8 - view.posY;
                float d = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (d > far || !viewport.isBoxVisible((c.cx << 4) + 8, (c.cy << 4) + 8, (c.cz << 4) + 8, 8.0F)) {
                    continue;
                }
                // Видимость — по графу Celeritas (пирамида и перекрытие): закрытое камнем дырой не считается
                if (cw.renderTracker.contains(c.cx, c.cy, c.cz)) {
                    if (!rsm.isSectionVisible(c.cx, c.cy, c.cz) || rsm.isSectionBuilt(c.cx, c.cy, c.cz)) {
                        continue;
                    }
                } else if (!visibleNeighbor(rsm, c.cx, c.cy, c.cz)) {
                    // Ещё не секция (ждёт соседей): дыра, только если рядом видимая секция
                    continue;
                }
                holes++;
                nearest = Math.min(nearest, d);
            }
        }
        RenderStats.holes = holes;
        RenderStats.nearestHole = holes == 0 ? -1 : nearest;
    }

    /** Видна ли графом Celeritas секция-сосед по грани */
    private static boolean visibleNeighbor(RenderSectionManager rsm, int x, int y, int z) {
        return rsm.isSectionVisible(x - 1, y, z) || rsm.isSectionVisible(x + 1, y, z)
            || rsm.isSectionVisible(x, y - 1, z)
            || rsm.isSectionVisible(x, y + 1, z)
            || rsm.isSectionVisible(x, y, z - 1)
            || rsm.isSectionVisible(x, y, z + 1);
    }
}

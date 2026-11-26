package io.github.extendedheight.api.gen;

import net.minecraft.world.World;

import cpw.mods.fml.common.eventhandler.Event;

/** Куб загружен или выгружен (шина MinecraftForge.EVENT_BUS). <b>Экспериментальное API</b> (кубический мир, C2). */
public abstract class CubeEvent extends Event {

    public final World world;
    public final int cx, cy, cz;

    protected CubeEvent(World world, int cx, int cy, int cz) {
        this.world = world;
        this.cx = cx;
        this.cy = cy;
        this.cz = cz;
    }

    /** Куб вставлен в мир: с диска или после генерации */
    public static class Load extends CubeEvent {

        /** Экспериментальное (API 1.1): куб только что создан генератором, а не прочитан с диска */
        public final boolean isNew;

        public Load(World world, int cx, int cy, int cz) {
            this(world, cx, cy, cz, false);
        }

        /** Экспериментальное (API 1.1): с признаком «только что сгенерирован» */
        public Load(World world, int cx, int cy, int cz, boolean isNew) {
            super(world, cx, cy, cz);
            this.isNew = isNew;
        }
    }

    /** Куб снимается с мира: данные уже записаны */
    public static class Unload extends CubeEvent {

        public Unload(World world, int cx, int cy, int cz) {
            super(world, cx, cy, cz);
        }
    }
}

package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.List;

import cpw.mods.fml.common.Loader;

/** C7: моды, с которыми кубический мир не работает (проект, 8.3): отказ с понятным сообщением */
public final class CubicCompat {

    private CubicCompat() {}

    /** Несовместимые моды и настройки; пусто — можно */
    public static List<String> problems() {
        List<String> out = new ArrayList<>();
        // Свой формат секций и пакетов: наш куб — ванильные 12-битные id
        if (Loader.isModLoaded("neid")) {
            out.add("NotEnoughIDs (own block storage format)");
        }
        if (Loader.isModLoaded("endlessids")) {
            out.add("EndlessIDs (own block storage format)");
        }
        if (Loader.isModLoaded("chunkapi")) {
            out.add("ChunkAPI (own chunk storage and packets)");
        }
        if (phosphorEnabled()) {
            out.add("ArchaicFix Phosphor lighting (set B:enablePhosphor=false in config/archaicfix.cfg)");
        }
        return out;
    }

    /** ArchaicFix с включённым Phosphor: свой свет колонки */
    static boolean phosphorEnabled() {
        if (!Loader.isModLoaded("archaicfix")) {
            return false;
        }
        try {
            Class<?> c = Class.forName("org.embeddedt.archaicfix.config.ArchaicConfig");
            return c.getField("enablePhosphor")
                .getBoolean(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            // Другая версия ArchaicFix: поле не нашлось — не мешаем
            return false;
        }
    }

    /** Текст отказа или null */
    public static String refusal() {
        List<String> p = problems();
        if (p.isEmpty()) {
            return null;
        }
        return "ExtendedHeight: this world is a cubic world (infinite height, experimental), and it does not work with: "
            + String.join("; ", p)
            + ". Remove or reconfigure them to open this world. Other worlds are not affected.";
    }

    /** Сервер: отказ открыть кубический мир — исключение с текстом (мир не открывается и не портится) */
    public static void check() {
        String r = refusal();
        if (r != null) {
            io.github.extendedheight.ExtendedHeightMod.LOG.error(r);
            throw new IllegalStateException(r);
        }
    }
}

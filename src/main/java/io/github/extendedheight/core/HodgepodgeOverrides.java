package io.github.extendedheight.core;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraft.launchwrapper.Launch;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Настройки Hodgepodge, несовместимые с расширенной высотой, выключаются принудительно.
 * <p>
 * {@code earlyChunkTileCoordinateCheck} (по умолчанию включена) считает допустимыми высоты 0–255 и роняет игру при
 * тайл-энтити ниже нуля (печь в деревне на y −130); она лишь уточняет сообщение об ошибке. Hodgepodge читает свой cfg в
 * конструкторе coremod, а применять ли миксин проверки ({@code minecraft.world.chunk.MixinChunk}), решает позже, когда
 * GTNHMixins собирает ранние миксины, — после конструкторов всех coremod. Поэтому из конструктора нашего
 * ({@link EhLoadingPlugin}) при любом их порядке: cfg переписывается (Hodgepodge после нас прочтёт {@code false}, и в
 * следующих запусках тоже), а поле уже прочитанной настройки ставится в {@code false} (Hodgepodge был раньше нас).
 */
public final class HodgepodgeOverrides {

    private static final Logger LOG = LogManager.getLogger("extendedheight");

    private static final String CONFIG_CLASS = "com.mitchej123.hodgepodge.config.FixesConfig";

    private static final String OPTION = "earlyChunkTileCoordinateCheck";

    /** B:earlyChunkTileCoordinateCheck=<значение> в любой категории config/hodgepodge.cfg */
    private static final Pattern LINE = Pattern.compile("^(\\s*B:\"?" + OPTION + "\"?\\s*=\\s*)(\\S*)(\\s*)$");

    private HodgepodgeOverrides() {}

    public static void apply() {
        if (MixinPlugin.mixinsDisabled()
            || HodgepodgeOverrides.class.getResource("/" + CONFIG_CLASS.replace('.', '/') + ".class") == null) {
            return;
        }
        rewriteConfig();
        setLoadedOption();
    }

    private static void rewriteConfig() {
        File home = Launch.minecraftHome != null ? Launch.minecraftHome : new File(".");
        File cfg = new File(new File(home, "config"), "hodgepodge.cfg");
        try {
            if (!cfg.isFile()) {
                // первый запуск: Hodgepodge дополнит файл своими настройками по умолчанию, нашу оставит
                cfg.getParentFile()
                    .mkdirs();
                Files.write(
                    cfg.toPath(),
                    ("fixes {\n    B:" + OPTION + "=false\n}\n").getBytes(StandardCharsets.UTF_8));
                LOG.info("Created {} with Hodgepodge's {}=false (required by ExtendedHeight)", cfg, OPTION);
                return;
            }
            List<String> lines = Files.readAllLines(cfg.toPath(), StandardCharsets.UTF_8);
            List<String> out = new ArrayList<>(lines.size());
            boolean changed = false;
            for (String line : lines) {
                Matcher m = LINE.matcher(line);
                if (m.matches() && !"false".equalsIgnoreCase(m.group(2))) {
                    line = m.group(1) + "false" + m.group(3);
                    changed = true;
                }
                out.add(line);
            }
            if (changed) {
                Files.write(cfg.toPath(), out, StandardCharsets.UTF_8);
                LOG.warn(
                    "Hodgepodge's {} crashes the game on block entities below y 0: set to false in {} by ExtendedHeight",
                    OPTION,
                    cfg);
            }
        } catch (IOException | RuntimeException e) {
            LOG.error("Could not set Hodgepodge's {}=false in {}: set it by hand", OPTION, cfg, e);
        }
    }

    private static void setLoadedOption() {
        try {
            Field f = Class.forName(CONFIG_CLASS, true, Launch.classLoader)
                .getField(OPTION);
            f.setBoolean(null, false);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            LOG.error("Could not turn off Hodgepodge's {}: set it to false in config/hodgepodge.cfg", OPTION, e);
        }
    }
}

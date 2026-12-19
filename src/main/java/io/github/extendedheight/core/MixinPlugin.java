package io.github.extendedheight.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraft.launchwrapper.Launch;

import org.apache.logging.log4j.LogManager;
import org.spongepowered.asm.lib.tree.AbstractInsnNode;
import org.spongepowered.asm.lib.tree.ClassNode;
import org.spongepowered.asm.lib.tree.MethodInsnNode;
import org.spongepowered.asm.lib.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Плагин миксинов: выключатель для baseline самотеста и выбор миксинов под Angelica, Hodgepodge и Distant Horizons */
public class MixinPlugin implements IMixinConfigPlugin {

    public static final String DISABLE_FILE = "extendedheight-disable-mixins";

    private static final boolean DISABLED = Boolean.getBoolean("extendedheight.disableMixins")
        || new File(DISABLE_FILE).exists();

    public static boolean mixinsDisabled() {
        return DISABLED;
    }

    /** Маркер профайлера генерации: миксины profile применяются, в том числе в baseline */
    public static final String PROFILE_FILE = "extendedheight-profile-worldgen";

    private static final boolean PROFILE = Boolean.getBoolean("extendedheight.profileWorldgen")
        || new File(PROFILE_FILE).exists();

    public static boolean profileWorldgen() {
        return PROFILE;
    }

    /** Маркер сторожа потоков G5: обращение рабочего потока рельефа к World — исключение */
    public static final String THREAD_GUARD_FILE = "extendedheight-thread-guard";

    private static final boolean THREAD_GUARD = Boolean.getBoolean("extendedheight.threadGuard")
        || new File(THREAD_GUARD_FILE).exists();

    public static boolean threadGuard() {
        return THREAD_GUARD;
    }

    @Override
    public void onLoad(String mixinPackage) {
        if (DISABLED) {
            LogManager.getLogger("extendedheight")
                .warn("ExtendedHeight mixins are DISABLED (self-test baseline mode)");
        }
        if (PROFILE) {
            LogManager.getLogger("extendedheight")
                .warn("ExtendedHeight world generation profiler is ON (profile mixins applied)");
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    /** С Angelica миксины ванильного рендера не применяются — диапазон получает Angelica */
    private static final boolean ANGELICA = MixinPlugin.class
        .getResource("/com/gtnewhorizons/angelica/loading/AngelicaTweaker.class") != null;

    public static boolean angelicaPresent() {
        return ANGELICA;
    }

    /** Обработчики кубического мира в миксинах Angelica: миксин → обработчики, без которых мир не открывается */
    private static final String[][] ANGELICA_CUBIC_HANDLERS = {
        { "MixinAngelicaRenderSectionManager", "eh$cubicFlag", "eh$cubicEmpty" },
        { "MixinRenderSectionManagerCubic", "eh$cubicChunkAdded", "eh$cubicChunkRemoved" },
        { "MixinCeleritasWorldRenderer", "eh$cubicEvents", "eh$cubicInit" },
        { "MixinWorldSlice", "eh$cubicStorageArray" } };

    /** Классы Angelica — цели этих миксинов (грузятся заранее, чтобы проверка была полной) */
    public static final String[] ANGELICA_CUBIC_TARGETS = {
        "com.gtnewhorizons.angelica.rendering.celeritas.AngelicaRenderSectionManager",
        "org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager",
        "com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer",
        "com.gtnewhorizons.angelica.rendering.celeritas.world.WorldSlice" };

    /** Вызовы обработчиков, найденные в применённых классах: «миксин#обработчик» */
    private static final Set<String> ANGELICA_CUBIC_WIRED = ConcurrentHashMap.newKeySet();

    /** Обработчики кубического мира, которые не встали в код Angelica (пусто — версия совместима) */
    public static List<String> angelicaCubicMissing() {
        List<String> missing = new ArrayList<>();
        for (String[] h : ANGELICA_CUBIC_HANDLERS) {
            for (int i = 1; i < h.length; i++) {
                if (!ANGELICA_CUBIC_WIRED.contains(h[0] + "#" + h[i])) {
                    missing.add(h[0] + "." + h[i]);
                }
            }
        }
        return missing;
    }

    /** После применения миксина Angelica: какие обработчики кубического мира реально вызываются из её кода */
    private static void checkAngelicaCubic(ClassNode target, String mixinClassName) {
        String simple = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        for (String[] h : ANGELICA_CUBIC_HANDLERS) {
            if (!h[0].equals(simple)) {
                continue;
            }
            for (MethodNode m : target.methods) {
                for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (!(insn instanceof MethodInsnNode)) {
                        continue;
                    }
                    String name = ((MethodInsnNode) insn).name;
                    for (int i = 1; i < h.length; i++) {
                        if (name.equals(h[i]) || name.endsWith("$" + h[i])) {
                            ANGELICA_CUBIC_WIRED.add(h[0] + "#" + h[i]);
                        }
                    }
                }
            }
        }
    }

    /** Методы WorldServer, где встал обработчик eh$tickAdded (нужно 2) */
    private static volatile int tickAddedWired;

    /** Индекс тиков по кубам кубического мира: вставка встала в оба метода постановки тика */
    public static boolean tickIndexWired() {
        return tickAddedWired >= 2;
    }

    /** Сколько методов цели вызывают обработчик name */
    private static int countHandlerCalls(ClassNode target, String name) {
        int n = 0;
        for (MethodNode m : target.methods) {
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode) {
                    String s = ((MethodInsnNode) insn).name;
                    if (s.equals(name) || s.endsWith("$" + name)) {
                        n++;
                        break;
                    }
                }
            }
        }
        return n;
    }

    /** Distant Horizons (бэкпорт GTNH): миксины compat.dh на его обёртки чанка и уровня */
    private static final boolean DISTANT_HORIZONS = MixinPlugin.class
        .getResource("/com/seibel/distanthorizons/common/wrappers/chunk/ChunkWrapper.class") != null;

    /** Dynamic Surroundings с погодой: заменяет addRainParticles и renderRainSnow */
    private static final boolean DYNAMIC_SURROUNDINGS = MixinPlugin.class
        .getResource("/org/blockartistry/mod/DynSurround/mixins/early/MixinEntityRenderer.class") != null;

    /** Метод, который MixinSpawnerAnimals_optimizeSpawning из Hodgepodge добавляет в SpawnerAnimals */
    static final String HODGEPODGE_SPAWN_METHOD = "hodgepodge$getRandomPosInChunk";

    /** Класс миксина: до 2.8 — в minecraft, с 2.8 — в minecraft/world */
    private static final String[] HODGEPODGE_SPAWN_MIXIN = {
        "/com/mitchej123/hodgepodge/mixins/early/minecraft/MixinSpawnerAnimals_optimizeSpawning.class",
        "/com/mitchej123/hodgepodge/mixins/early/minecraft/world/MixinSpawnerAnimals_optimizeSpawning.class" };

    private static boolean hodgepodgeSpawnMixinPresent() {
        for (String path : HODGEPODGE_SPAWN_MIXIN) {
            if (MixinPlugin.class.getResource(path) != null) {
                return true;
            }
        }
        return false;
    }

    /** B:optimizeMobSpawning=<значение> в любой категории config/hodgepodge.cfg */
    private static final Pattern HODGEPODGE_SPAWN_OPTION = Pattern
        .compile("^\\s*B:\"?optimizeMobSpawning\"?\\s*=\\s*(\\S*)\\s*$");

    private static Boolean hodgepodgeSpawning;

    /** Применяет ли Hodgepodge optimizeSpawning: читаем его cfg как Forge (по умолчанию true), проверка в postApply */
    public static synchronized boolean hodgepodgeSpawningPresent() {
        if (hodgepodgeSpawning == null) {
            hodgepodgeSpawning = hodgepodgeSpawnMixinPresent()
                && readHodgepodgeSpawningOption();
            LogManager.getLogger("extendedheight")
                .info(
                    "Hodgepodge optimizeMobSpawning {}: the compatibility mixin for its spawn position is {}",
                    hodgepodgeSpawning ? "is active" : "is not active",
                    hodgepodgeSpawning ? "applied" : "skipped");
        }
        return hodgepodgeSpawning;
    }

    private static boolean readHodgepodgeSpawningOption() {
        File home = Launch.minecraftHome != null ? Launch.minecraftHome : new File(".");
        File cfg = new File(new File(home, "config"), "hodgepodge.cfg");
        if (!cfg.isFile()) {
            return true;
        }
        try {
            for (String line : Files.readAllLines(cfg.toPath(), StandardCharsets.UTF_8)) {
                Matcher m = HODGEPODGE_SPAWN_OPTION.matcher(line);
                if (m.matches()) {
                    return !"false".equalsIgnoreCase(m.group(1));
                }
            }
        } catch (IOException | RuntimeException e) {
            LogManager.getLogger("extendedheight")
                .warn("Could not read {}, assuming Hodgepodge's default optimizeMobSpawning=true", cfg, e);
        }
        return true;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName.contains(".early.profile.")) {
            return PROFILE;
        }
        if (mixinClassName.contains(".early.guard.")) {
            return THREAD_GUARD && !DISABLED;
        }
        if (mixinClassName.endsWith(".compat.MixinSpawnerAnimalsHodgepodge")) {
            return !DISABLED && hodgepodgeSpawningPresent();
        }
        if (ANGELICA && (mixinClassName.endsWith(".client.MixinRenderGlobal")
            || mixinClassName.endsWith(".client.MixinRenderGlobalSky")
            || mixinClassName.endsWith(".client.MixinEntityRendererFogTint")
            || mixinClassName.endsWith(".client.MixinEntityRendererDistance"))) {
            return false;
        }
        // Миксины на классы Angelica (вариант B) есть только вместе с Angelica
        if (!ANGELICA && mixinClassName.contains(".client.angelica.")) {
            return false;
        }
        if (!DISTANT_HORIZONS && mixinClassName.contains(".compat.dh.")) {
            return false;
        }
        // Dynamic Surroundings overwrites addRainParticles and renderRainSnow (its own rain) at priority 1001: an
        // injector of a lower priority into a method so merged stops the game
        if (DYNAMIC_SURROUNDINGS && mixinClassName.endsWith(".client.MixinRainBiomeAt")) {
            return false;
        }
        return !DISABLED;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    /** Hodgepodge добавил свой метод спавна, а наш миксин пропущен — падаем при загрузке класса */
    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        if (mixinClassName.contains(".client.angelica.")) {
            checkAngelicaCubic(targetClass, mixinClassName);
        }
        if (mixinClassName.endsWith(".cubic.MixinWorldServerCubic")) {
            tickAddedWired = countHandlerCalls(targetClass, "eh$tickAdded");
            if (!tickIndexWired()) {
                // Чужой мод (например, индекс тиков Hodgepodge) уже занял TreeSet.add: индекс выключен
                LogManager.getLogger("extendedheight")
                    .warn(
                        "Cubic worlds: per-cube scheduled tick index is off ({}/2 hooks applied, another mod redirects "
                            + "WorldServer TreeSet.add); cube save scans the tick queue instead",
                        tickAddedWired);
            }
        }
        if (mixinClassName.endsWith(".early.MixinSpawnerAnimals") && !hodgepodgeSpawningPresent()) {
            for (MethodNode method : targetClass.methods) {
                if (HODGEPODGE_SPAWN_METHOD.equals(method.name)) {
                    throw new IllegalStateException(
                        "ExtendedHeight: Hodgepodge's optimized mob spawning (" + HODGEPODGE_SPAWN_METHOD
                            + ") is applied to SpawnerAnimals, but its config was read as disabled, so the "
                            + "ExtendedHeight compatibility mixin was skipped. Please report this with "
                            + "config/hodgepodge.cfg and the Hodgepodge version.");
                }
            }
        }
    }
}

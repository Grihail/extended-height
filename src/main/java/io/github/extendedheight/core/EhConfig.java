package io.github.extendedheight.core;

import java.io.File;
import java.util.Locale;

import net.minecraft.world.WorldType;
import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;

import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.selftest.SelfTest;

/** config/extendedheight.cfg: world — высота новых ванильных миров (сервер), void — эффекты пустоты (клиент) */
public final class EhConfig {

    public static final String CATEGORY_WORLD = "world";
    public static final String CATEGORY_VOID = "void";
    public static final String CATEGORY_GENERATION = "generation";
    public static final int DEFAULT_MIN_Y = -256;
    public static final int DEFAULT_MAX_HEIGHT = 512;
    private static final WorldType[] VANILLA_WORLD_TYPES = { WorldType.DEFAULT, WorldType.FLAT, WorldType.LARGE_BIOMES,
        WorldType.AMPLIFIED, WorldType.DEFAULT_1_1 };
    /**
     * Версия формата конфига; 2: voidFog auto/off/on, voidParticleIntensity — множитель; 3: категория generation; 4:
     * terrainThreads 2
     */
    public static final int CONFIG_VERSION = 4;

    public enum FogSetting {
        /** Решает мир (без своего выбора — тумана нет) */
        AUTO,
        /** Никогда */
        OFF,
        /** Для миров без своего выбора: ванильный туман пустоты от minY; мир не переопределяет */
        ON
    }

    /** Миры без своего выбора: частицы пустоты ниже minY + 8 вместо ванильного y 8 */
    public static volatile boolean voidParticlesFollowMinY = false;
    /** Множитель количества частиц мира, 0..1 */
    public static volatile double voidParticleIntensity = 1.0D;
    public static volatile FogSetting voidFog = FogSetting.AUTO;
    /** Верхние миры ванильных типов: ванильное затемнение пустоты от y 0, как без мода */
    public static volatile boolean vanillaWorldVoidFog = true;
    /** Диапазон новых ванильных миров; {@link HeightRange#VANILLA}, если в конфиге 0..255 */
    public static volatile HeightRange vanillaWorldRange = HeightRange.of(DEFAULT_MIN_Y, DEFAULT_MAX_HEIGHT - 1);

    /** G2: генерация впереди игроков в свободное время тика; только расширенные измерения (решение В8) */
    public static volatile boolean pregenAhead = true;
    /** Новые чанки, которых ждёт игрок, — из пула потоков по готовности (PlayerChunkQueue) */
    public static volatile boolean asyncPlayerChunks = true;
    /** G2: кольцо чанков за дальностью прорисовки, которое готовится заранее */
    public static volatile int pregenRadius = 3;
    /** G2: упреждение по скорости игрока, секунд */
    public static volatile double pregenLookaheadSeconds = 3.0D;
    /** G2: бюджет генерации заранее на тик, мс (не больше остатка до 50 мс) */
    public static volatile int tickBudgetMs = 10;
    /** G3: свет светящихся блоков при заселении света чанка одним пакетом (lightEngine = batched) */
    public static volatile boolean batchedEmitterLight = false;
    /** G2: больше подготовленных и никем не видимых чанков не держим */
    public static volatile int maxPreparedChunks = 1024;
    /** G4: первичный небесный свет чанка праймера — чистая функция над секциями */
    public static volatile boolean primerPureLight = true;
    /** G5: потоков рельефа для генераторов IParallelTerrain; -1 — четверть ядер (до 4), 0 — выключено */
    public static volatile int terrainThreads = 2;
    /** G5: больше готовых колонок в кэше не держим */
    public static volatile int terrainCacheColumns = 256;
    /** G5: каждую N-ю колонку из пула пересчитать последовательно и сравнить; 0 — не проверять */
    public static volatile int terrainVerifyEvery = 0;
    /** G6: предел колонок в графе украшения (рельеф в работе и готовые); при переполнении граф строится заново */
    public static volatile int pipelineColumns = 1024;
    /** Расширенные миры: чанки по взгляду игрока — впереди генерируются и уходят клиенту первыми */
    public static volatile boolean viewFirst = true;
    /** Тип мира стенда «корни 2048» в меню создания мира */
    public static volatile boolean benchmarkWorldType = true;

    public static final String CATEGORY_CUBIC = "cubic";
    /** C5: вертикальная дальность кубического мира в кубах; 0 — как горизонтальная (дальность сервера) */
    public static volatile int cubicVerticalViewDistance = 0;
    /** C5: бюджет отправки кубов игроку за тик, КиБ несжатых данных */
    public static volatile int cubicSendBudgetKb = 512;

    private EhConfig() {}

    /** C5: вертикальная дальность сервера при горизонтальной h: ключ конфига или h, не больше 16 */
    public static int cubicVertical(int h) {
        int v = cubicVerticalViewDistance > 0 ? cubicVerticalViewDistance : defaultVertical(h);
        return Math.max(1, Math.min(RenderDistanceLimit.MAX_EXTENDED, v));
    }

    /** C7: вертикаль по умолчанию — как горизонталь, но не больше 12 (16 → 12: ¾, начало тумана) */
    public static int defaultVertical(int h) {
        return Math.min(h, 12);
    }

    public static void load(File file) {
        Configuration c = new Configuration(file);
        c.load();
        c.setCategoryComment(
            CATEGORY_VOID,
            "Client-side effects near the bottom of extended worlds (vanilla worlds are unchanged). A world can choose "
                + "its own effects; these options can only weaken or remove them.");
        int version = c.get(Configuration.CATEGORY_GENERAL, "configVersion", 1, "Do not change.")
            .getInt();

        c.setCategoryComment(
            CATEGORY_WORLD,
            "Height of the overworld of vanilla world types (Default, Superflat, Large Biomes, Amplified, Default_1_1). "
                + "Applies only when a world is created: an existing world keeps the height stored in its level.dat. "
                + "Vanilla 1.7.10 values: minY = 0, maxHeight = 256.");
        int minY = c
            .get(
                CATEGORY_WORLD,
                "minY",
                DEFAULT_MIN_Y,
                "Lowest y where blocks can be placed. Multiple of 16, -1024..0. Default " + DEFAULT_MIN_Y
                    + ", vanilla 1.7.10: 0.")
            .getInt();
        int maxHeight = c.get(
            CATEGORY_WORLD,
            "maxHeight",
            DEFAULT_MAX_HEIGHT,
            "Build height limit: blocks can be placed below this y. Multiple of 16, at least 256, at most 128 sections "
                + "(2048 blocks) together with minY. Default "
                + DEFAULT_MAX_HEIGHT
                + ", vanilla 1.7.10: 256.")
            .getInt();
        String error = HeightRange.validate(minY, maxHeight - 1);
        if (error == null) {
            vanillaWorldRange = HeightRange.of(minY, maxHeight - 1);
        } else {
            vanillaWorldRange = HeightRange.VANILLA;
            ExtendedHeightMod.LOG.error(
                "Config {}: minY {} and maxHeight {} are invalid ({}); new worlds get the vanilla height 0..255",
                CATEGORY_WORLD,
                minY,
                maxHeight,
                error);
        }
        boolean migrate = version < CONFIG_VERSION && c.hasCategory(CATEGORY_VOID);

        voidParticlesFollowMinY = c.getBoolean(
            "voidParticlesFollowMinY",
            CATEGORY_VOID,
            false,
            "For worlds without their own void effects: true - void particles appear below (lowest y of the world + 8); "
                + "false - below y 8, as in vanilla, so the whole part of the world below 0 has them.");

        Property intensity = c.get(
            CATEGORY_VOID,
            "voidParticleIntensity",
            1.0D,
            "Multiplier of the amount of void particles the world shows: 1 = as the world intends, 0 = none. "
                + "(Worlds without their own void effects show half of the vanilla amount.)",
            0.0D,
            1.0D);
        if (migrate) {
            // Версия 1: доля от ванили, 0.5 по умолчанию — теперь встроенное количество
            double old = intensity.getDouble(0.5D);
            intensity.set(Math.min(1.0D, old / VoidEffectsResolver.BUILT_IN_INTENSITY));
            ExtendedHeightMod.LOG.info(
                "Config migrated: voidParticleIntensity {} (relative to vanilla) -> {} (multiplier)",
                old,
                intensity.getDouble());
        }
        voidParticleIntensity = Math.max(0.0D, Math.min(1.0D, intensity.getDouble(1.0D)));

        Property fog = c.get(
            CATEGORY_VOID,
            "voidFog",
            "auto",
            "Vanilla void darkening (fog and sky turn black towards the bottom, the fog closes in near the bottom in "
                + "survival), measured from the lowest y of the world. auto - as the world decides (worlds without their "
                + "own void effects: off); off - never; on - also in worlds without their own void effects (cannot "
                + "switch it on in a world that switched it off).",
            new String[] { "auto", "off", "on" });
        String value = fog.getString()
            .trim()
            .toLowerCase(Locale.ROOT);
        if ("true".equals(value) || "false".equals(value)) {
            // Версия 1 была boolean: true = on, false = по умолчанию (теперь auto)
            value = "true".equals(value) ? "on" : "auto";
            fog.set(value);
        }
        voidFog = "off".equals(value) ? FogSetting.OFF : "on".equals(value) ? FogSetting.ON : FogSetting.AUTO;

        vanillaWorldVoidFog = c.getBoolean(
            "vanillaWorldVoidFog",
            CATEGORY_VOID,
            true,
            "Overworld of vanilla world types (Default, Superflat, Large Biomes, Amplified, Default_1_1): true - vanilla "
                + "void darkening measured from y 0, as without the mod: fog and sky turn black towards y 0, and below "
                + "y 0 the fog closes in to a few blocks in survival (blindness); false - no darkening. voidFog = off "
                + "switches it off too.");

        loadGeneration(c);
        loadCubic(c);
        if (version < 4 && terrainThreads == -1) {
            // Старое «ядра минус 2» занимало весь процессор: переходим на 2 потока
            terrainThreads = 2;
            c.get(CATEGORY_GENERATION, "terrainThreads", 2)
                .set(2);
        }

        c.get(Configuration.CATEGORY_GENERAL, "configVersion", 1)
            .set(CONFIG_VERSION);
        if (c.hasChanged()) {
            c.save();
        }
    }

    private static void loadGeneration(Configuration c) {
        c.setCategoryComment(
            CATEGORY_GENERATION,
            "World generation speed-ups (server), only in extended dimensions: vanilla-height worlds always run "
                + "vanilla code. They change when chunks are generated, not what is generated.");
        pregenAhead = c.getBoolean(
            "pregenAhead",
            CATEGORY_GENERATION,
            true,
            "Generate chunks ahead of moving players in the spare time of server ticks, so that walking or flying into "
                + "new terrain does not stall the tick. Turns itself off when Hodgepodge throttleChunkGeneration is on.");
        asyncPlayerChunks = c.getBoolean(
            "asyncPlayerChunks",
            CATEGORY_GENERATION,
            true,
            "New chunks a player waits for (joining, moving) in a world with a parallel terrain generator are made in its "
                + "worker threads and sent as they are ready, nearest first, as in 26.3, instead of stopping the server "
                + "until every chunk in view is made. The world is the same.");
        pregenRadius = c.getInt(
            "pregenRadius",
            CATEGORY_GENERATION,
            3,
            0,
            16,
            "Chunks beyond the view distance that are prepared ahead.");
        pregenLookaheadSeconds = c.getFloat(
            "pregenLookaheadSeconds",
            CATEGORY_GENERATION,
            3.0F,
            0.0F,
            20.0F,
            "How far ahead along the player's movement to prepare chunks, in seconds of movement.");
        tickBudgetMs = c.getInt(
            "tickBudgetMs",
            CATEGORY_GENERATION,
            10,
            1,
            45,
            "Time per tick for generating ahead, in milliseconds; never more than what is left of the 50 ms tick.");
        maxPreparedChunks = c.getInt(
            "maxPreparedChunks",
            CATEGORY_GENERATION,
            1024,
            0,
            65536,
            "Prepared chunks that no player sees yet are kept up to this number; the rest are saved and unloaded.");
        String engine = c
            .getString(
                "lightEngine",
                CATEGORY_GENERATION,
                "vanilla",
                "Light of new chunks: vanilla - block by block, as in vanilla; batched - the light of glowing blocks "
                    + "(lava, glowstone) is spread in one pass per chunk instead of one pass per block.",
                new String[] { "vanilla", "batched" })
            .trim()
            .toLowerCase(Locale.ROOT);
        batchedEmitterLight = "batched".equals(engine);
        primerPureLight = c.getBoolean(
            "primerPureLight",
            CATEGORY_GENERATION,
            true,
            "ExtendedChunkPrimer: compute the first sky light and height map of a new chunk directly over its "
                + "sections (bit-identical to generateSkylightMap) instead of block by block through the world.");
        terrainThreads = c.getInt(
            "terrainThreads",
            CATEGORY_GENERATION,
            2,
            -1,
            64,
            "Worker threads that compute the terrain of generators built on the parallel terrain API ahead of the "
                + "player, at the lowest priority: -1 - a quarter of the CPU cores (1 to 4), 0 - off (terrain is computed on the "
                + "server thread). More threads finish sooner but take CPU from other mods.");
        terrainCacheColumns = c.getInt(
            "terrainCacheColumns",
            CATEGORY_GENERATION,
            256,
            1,
            65536,
            "Columns of terrain computed ahead and kept until the server needs them; older ones are dropped.");
        terrainVerifyEvery = c.getInt(
            "terrainVerifyEvery",
            CATEGORY_GENERATION,
            0,
            0,
            1000000,
            "Debugging: every N-th column from the worker threads is computed again on the server thread and "
                + "compared; differences are logged. 0 - off.");
        pipelineColumns = c.getInt(
            "pipelineColumns",
            CATEGORY_GENERATION,
            1024,
            64,
            65536,
            "Generators with parallel decoration: columns held in memory by the decoration pipeline (terrain being "
                + "decorated and finished columns); when exceeded, the pipeline starts over (same result, more work).");
        viewFirst = c.getBoolean(
            "viewFirst",
            CATEGORY_GENERATION,
            true,
            "Extended worlds: new chunks in the direction the player looks (and moves) are generated, lit and sent "
                + "first, then the sides, then those behind. Off - nearest first, as in vanilla. The world is the same.");
        benchmarkWorldType = c.getBoolean(
            "benchmarkWorldType",
            CATEGORY_GENERATION,
            true,
            "Adds the benchmark world types \"Roots 2048\" (y -1024..1023, stone roots through the whole height) and "
                + "\"Roots Infinite\" (EXPERIMENTAL cubic world, infinite height) to the world creation menu. Needs a "
                + "restart.");
    }

    private static void loadCubic(Configuration c) {
        c.setCategoryComment(
            CATEGORY_CUBIC,
            "EXPERIMENTAL cubic worlds (infinite height, made of 16x16x16 cubes). A cubic world cannot be opened by "
                + "older versions of the mod.");
        cubicVerticalViewDistance = c.getInt(
            "verticalViewDistance",
            CATEGORY_CUBIC,
            0,
            0,
            RenderDistanceLimit.MAX_EXTENDED,
            "Server: cubes loaded and sent above and below each player. 0 - automatic: the horizontal view distance, "
                + "but not more than 12 (at 16 this is where the distance fog starts). Never more than the player's own "
                + "render distance.");
        cubicSendBudgetKb = c.getInt(
            "sendBudgetKb",
            CATEGORY_CUBIC,
            512,
            16,
            16384,
            "Server: uncompressed cube data sent to one player per tick, in KiB; the nearest cubes in the direction "
                + "of view go first.");
    }

    public static boolean isVanillaWorldType(WorldType type) {
        for (WorldType vanilla : VANILLA_WORLD_TYPES) {
            if (vanilla == type) {
                return true;
            }
        }
        return false;
    }

    /** Регистрирует {@link #vanillaWorldRange} для ванильных типов миров; не в самотесте, кроме стенда compat */
    public static void registerVanillaWorldTypes() {
        // Стенды compat, worldgen и route меряют мир как в игре: высота ванильных типов из конфига
        String phase = SelfTest.phase();
        if (vanillaWorldRange.isVanilla()
            || SelfTest.isActive() && !"compat".equals(phase) && !"worldgen".equals(phase) && !"route".equals(phase)) {
            return;
        }
        for (WorldType type : VANILLA_WORLD_TYPES) {
            RangeRegistry.registerWorldType(type, vanillaWorldRange);
        }
        ExtendedHeightMod.LOG.info("New overworlds of vanilla world types: height range {}", vanillaWorldRange);
    }
}

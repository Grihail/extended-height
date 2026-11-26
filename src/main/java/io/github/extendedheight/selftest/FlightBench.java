package io.github.extendedheight.selftest;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.SoundCategory;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.MathHelper;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.ChunkEvent;

import org.lwjgl.opengl.Display;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.gen.CubicWorlds;
import io.github.extendedheight.client.CubeRebuild;
import io.github.extendedheight.client.RenderStats;
import io.github.extendedheight.core.EhConfig;
import io.github.extendedheight.core.GenProfiler;
import io.github.extendedheight.core.ICubicChunk;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.MixinPlugin;
import io.github.extendedheight.core.SpawnTiming;
import io.github.extendedheight.core.YBounds;
import io.github.extendedheight.core.cubic.ClientCubicWorld;
import io.github.extendedheight.core.cubic.Cube;
import io.github.extendedheight.core.cubic.CubicColumn;
import io.github.extendedheight.core.cubic.CubicHooks;
import io.github.extendedheight.core.cubic.CubicWorld;
import io.github.extendedheight.core.gen.DecoratePipeline;
import io.github.extendedheight.core.gen.PregenScheduler;
import io.github.extendedheight.core.gen.TerrainPool;
import io.github.extendedheight.net.CubicPackets;
import io.github.extendedheight.net.ExtPackets;
import io.github.extendedheight.selftest.bench2048.RootsCubicWorldType;
import io.github.extendedheight.selftest.bench2048.RootsWorldType;

/** Фаза flight: одиночный мир ehbench2048, полёт по отрезкам в новых областях, замер тиков сервера и кадров */
public final class FlightBench {

    private static final int SETTLE_TICKS = 100;
    private static final int WORLD_TIMEOUT_TICKS = 20 * 300;
    /** Готовность мира: столько тиков сервера после входа и чанков у клиента */
    private static final int READY_SERVER_TICKS = 40;
    private static final int READY_CLIENT_CHUNKS = 9;
    /** Расстояние между областями отрезков, блоков */
    private static final double AREA_STEP = 4096;
    private static final double AREA_BASE = 16384.5;
    /** Допуск расхождения клиента и сервера в конце отрезка, блоков */
    private static final double FOLLOW_TOLERANCE = 32;
    private static final int MAX_LONG_TICKS = 300;

    private static WorldType worldType;

    /** Отрезок маршрута: направление, скорость и длительность */
    private static final class Segment {

        final int index;
        final String name;
        final double dx, dy, dz, speed;
        final double startX, startY, startZ;
        final float yaw, pitch;
        final int moveTicks;
        /** Сдвиг по высоте до ближайшего воздуха (отрезки «смотреть с места») */
        double yShift;

        Segment(int index, String name, double dx, double dy, double dz, double speed, double startY, int moveTicks,
            float yaw, float pitch) {
            this.index = index;
            this.name = name;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
            this.speed = speed;
            this.startX = AREA_BASE + index * AREA_STEP;
            this.startY = startY;
            this.startZ = AREA_BASE;
            this.moveTicks = moveTicks;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        double x(int t) {
            return startX + dx * speed / 20.0 * t;
        }

        double y(int t) {
            return startY + yShift + dy * speed / 20.0 * t;
        }

        double z(int t) {
            return startZ + dz * speed / 20.0 * t;
        }
    }

    private enum State {
        WAIT_MENU,
        WAIT_WORLD,
        WARM,
        MOVE,
        /** C6: проверка движения игрока */
        PHYSICS,
        /** C6: сохранение мира до выхода: окно отвечает, пока сервер пишет */
        FLUSH,
        DONE
    }

    /** C6: проверка движения (отрезок physics) или null */
    private MovePhysics physics;

    private final SelfTest report;
    private final int minY, maxY;
    private final List<Segment> segments = new ArrayList<>();
    private final int warmTicks;
    private final int viewDistance;
    /** Предел FPS стенда (260 — без предела) */
    private final int fpsLimit;
    private final long seed;
    private final int sectionCount;
    private final ConcurrentLinkedQueue<Runnable> serverTasks = new ConcurrentLinkedQueue<>();

    private volatile State state = State.WAIT_MENU;
    private int ticks, stateTicks;
    private int segIndex;
    private int moveTick;
    /** Метка фазы для серверного потока: отрезок * 2 + (1 — движение), -1 — вне замера */
    private volatile int phaseTag = -1;

    // ---- данные серверного потока ----
    private long tickStart;
    private int serverTagAtStart = -1;
    private long[][] stagesAtStart;
    private final AtomicInteger loadsThisTick = new AtomicInteger();
    private volatile double serverX, serverY, serverZ;
    private volatile boolean serverHasPlayer;
    /** Тики: {метка, мс, x, y, z, загрузок} */
    private final ConcurrentLinkedQueue<double[]> serverTicks = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> longTicks = new ConcurrentLinkedQueue<>();
    private final AtomicInteger longTickCount = new AtomicInteger();
    /** Все завершённые тики сервера, для диагностики зависания */
    private final AtomicInteger serverTickCount = new AtomicInteger();
    /** Сервер внутри тика и начало этого тика: для замера зависания */
    private volatile boolean inTick;
    private volatile long tickStartShared;
    private final AtomicInteger serverLoadsTotal = new AtomicInteger();
    private final AtomicInteger clientLoadsTotal = new AtomicInteger();
    private long launchNanos;
    private long joinNanos;
    private int ticksAtJoin = -1;
    private final int readyTimeoutTicks;
    /** Стоянка через серверный /tp над местом входа, без удержания камеры */
    private final boolean hoverTp = Boolean.parseBoolean(SelfTest.property("hoverTp", "false"));

    // ---- данные клиентского потока ----
    private long lastFrame;
    private int lastBuilt;
    private boolean screenshotFrame;
    private long lastRebuild;
    private long lastCalls;
    private long[] marksAtMove = new long[4];
    private long[] cpuAtMove = new long[4];

    /** Время ЦП процесса, нс (-1 — недоступно) */
    private static long processCpu() {
        java.lang.management.OperatingSystemMXBean os = java.lang.management.ManagementFactory
            .getOperatingSystemMXBean();
        return os instanceof com.sun.management.OperatingSystemMXBean
            ? ((com.sun.management.OperatingSystemMXBean) os).getProcessCpuTime()
            : -1;
    }

    /** Время ЦП главного потока клиента, нс */
    private static long mainThreadCpu() {
        return java.lang.management.ManagementFactory.getThreadMXBean()
            .getCurrentThreadCpuTime();
    }

    /** Кадры: {метка, мс, пересборок, мс пересборки, дыр, ближайшая дыра, вызовов пересборки} */
    private final List<double[]> frames = new ArrayList<>();
    private final AtomicIntegerArray serverLoads;
    private final AtomicIntegerArray clientLoads;
    private long[][] stagesAtMove;
    private final List<double[]> totalsTicks = new ArrayList<>();
    private boolean done;
    /** Чанки, вошедшие в дальность и ещё не пришедшие клиенту: ключ → {нс входа, класс направления} */
    private final Map<Long, double[]> viewPending = new HashMap<>();
    /** Чанки, уже вошедшие в дальность в этой области */
    private final Set<Long> viewSeen = new HashSet<>();
    /** Задержки прихода: {метка, класс, мс, 1 — не пришёл к концу фазы} */
    private final List<double[]> viewLatency = new ArrayList<>();
    private int viewTag = -1;
    private static final String[] VIEW_CLASSES = { "near", "front", "side", "back" };
    /** Снимки процессорного времени: начало прогрева и начало движения */
    private long[] cpuAtWarm, cpuAtMoveSnap;

    /** {стена, процесс, потоки пула, поток сервера}, нс */
    private static long[] cpuSnapshot() {
        long proc = 0;
        java.lang.management.OperatingSystemMXBean os = java.lang.management.ManagementFactory
            .getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean) {
            proc = ((com.sun.management.OperatingSystemMXBean) os).getProcessCpuTime();
        }
        java.lang.management.ThreadMXBean tb = java.lang.management.ManagementFactory.getThreadMXBean();
        long workers = 0, server = 0;
        for (java.lang.management.ThreadInfo ti : tb.getThreadInfo(tb.getAllThreadIds())) {
            if (ti == null) {
                continue;
            }
            long t = tb.getThreadCpuTime(ti.getThreadId());
            if (t < 0) {
                continue;
            }
            if (ti.getThreadName()
                .startsWith("EH terrain")) {
                workers += t;
            } else if ("Server thread".equals(ti.getThreadName())) {
                server += t;
            }
        }
        return new long[] { System.nanoTime(), proc, workers, server };
    }

    /** Загрузка процессора за фазу: доля всей машины и ядра процесса, пула, сервера */
    private void cpuReport(String p, String phase, long[] from, long[] to) {
        if (from == null || to == null) {
            return;
        }
        double wall = Math.max(1, to[0] - from[0]);
        int cores = Runtime.getRuntime()
            .availableProcessors();
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%scpu_%s machine_pct=%.1f process_cores=%.2f pool_cores=%.2f server_cores=%.2f seconds=%.1f",
                p,
                phase,
                100.0 * (to[1] - from[1]) / wall / cores,
                (to[1] - from[1]) / wall,
                (to[2] - from[2]) / wall,
                (to[3] - from[3]) / wall,
                wall / 1e9));
    }

    private FlightBench(SelfTest report) {
        this.report = report;
        this.minY = Integer.parseInt(SelfTest.property("flightMinY", "-1024"));
        this.maxY = Integer.parseInt(SelfTest.property("flightMaxY", "1023"));
        this.sectionCount = (maxY - minY + 1) >> 4;
        this.warmTicks = 20 * Integer.parseInt(SelfTest.property("warmSeconds", "15"));
        this.viewDistance = Integer.parseInt(SelfTest.property("viewDistance", "8"));
        this.fpsLimit = Integer.parseInt(SelfTest.property("fpsLimit", "260"));
        this.seed = Long.parseLong(SelfTest.property("seed", "20261018"));
        this.readyTimeoutTicks = 20 * Integer.parseInt(SelfTest.property("readyTimeoutSeconds", "600"));
        int segTicks = 20 * Integer.parseInt(SelfTest.property("segmentSeconds", "30"));
        int vertMax = 20 * Integer.parseInt(SelfTest.property("verticalMaxSeconds", "300"));
        double flightY = Double.parseDouble(SelfTest.property("flightY", "0"));
        double top = maxY - 8, bottom = minY + 8;
        double d = Math.sqrt(0.5);
        Set<String> filter = new HashSet<>();
        for (String s : SelfTest.property("segments", "")
            .split(",")) {
            if (!s.trim()
                .isEmpty()) {
                filter.add(s.trim());
            }
        }
        // Все отрезки с постоянными индексами: фильтр не меняет их области
        Segment[] all = { new Segment(0, "px10", 1, 0, 0, 10.9, flightY, segTicks, -90, 0),
            new Segment(1, "px21", 1, 0, 0, 21.6, flightY, segTicks, -90, 0),
            new Segment(2, "nz10", 0, 0, -1, 10.9, flightY, segTicks, 180, 0),
            new Segment(3, "nz21", 0, 0, -1, 21.6, flightY, segTicks, 180, 0),
            new Segment(4, "diag10", d, 0, d, 10.9, flightY, segTicks, -45, 0),
            new Segment(5, "diag21", d, 0, d, 21.6, flightY, segTicks, -45, 0),
            new Segment(6, "down21", 0, -1, 0, 21.6, top, verticalTicks(top - bottom, 21.6, vertMax), 0, 90),
            new Segment(7, "up10", 0, 1, 0, 10.9, bottom, verticalTicks(top - bottom, 10.9, vertMax), 0, -90),
            // Пике на элитрах: ~60 блоков/с вниз на всю высоту
            new Segment(8, "down60", 0, -1, 0, 60.0, top, verticalTicks(top - bottom, 60.0, vertMax), 0, 90),
            // Стоять на месте: растёт ли цена тика со временем (трава под навесами, досветка)
            new Segment(
                9,
                "hover",
                0,
                0,
                0,
                0.0,
                flightY,
                20 * Integer.parseInt(SelfTest.property("hoverSeconds", String.valueOf(segTicks / 20))),
                0,
                0),
            // Висеть на y 456 и смотреть вверх/вниз под 45°: край вертикального окна и туман
            new Segment(10, "up45", 0, 0, 0, 0.0, 456, segTicks, -45, -45),
            new Segment(11, "dn45", 0, 0, 0, 0.0, 456, segTicks, -45, 45),
            // Почти в зенит с y 456 и вниз под 45° у верха мира
            new Segment(12, "up80", 0, 0, 0, 0.0, 456, segTicks, -45, -80),
            new Segment(13, "top45", 0, 0, 0, 0.0, maxY - 60, segTicks, -45, 45),
            // Глубоко под ландшафтом: взгляд по горизонту и вниз
            new Segment(14, "cave0", 0, 0, 0, 0.0, -246, segTicks, -45, 0),
            new Segment(15, "cave60", 0, 0, 0, 0.0, -246, segTicks, -45, 60),
            new Segment(16, "caveup", 0, 0, 0, 0.0, -246, segTicks, -45, -45),
            // У верха мира под открытым небом: взгляд вверх — обычное небо
            new Segment(17, "topup", 0, 0, 0, 0.0, maxY - 60, segTicks, -45, -45),
            // Осмотр: стоянки в других областях и на других высотах (снимки биомов)
            new Segment(18, "look1", 0, 0, 0, 0.0, -250, segTicks, 0, 0),
            new Segment(19, "look2", 0, 0, 0, 0.0, 250, segTicks, 0, 0),
            new Segment(20, "look3", 0, 0, 0, 0.0, -700, segTicks, 0, 0),
            // Шаг игрока 4,3 б/с и полёт 10,9 б/с днём над ландшафтом: новые чанки впереди
            new Segment(21, "walk", 1, 0, 0, 4.3, 250, segTicks, -90, 10),
            new Segment(22, "fly", 1, 0, 0, 10.9, 250, segTicks, -90, 10),
            // Пике на элитрах сквозь окно 0…255: с y 520 до y 100, по 21 б/с вниз и вперёд
            new Segment(23, "band", d, -d, 0, 30.0, 520, verticalTicks(420, 30.0 * d, 0), -90, 45),
            // Точность float на |y| ~ 10⁶: первая половина по-ванильному, вторая с правкой; вид от 3-го лица с рамкой
            new Segment(24, "deep", 0, 0, 0, 0.0, flightY, segTicks, -45, 0),
            new Segment(25, "deepwalk", 1, 0, 0, 4.3, flightY, segTicks, -90, 20),
            new Segment(26, "high", 0, 0, 0, 0.0, -flightY, segTicks, -45, 0),
            // Элитры с y −4000 (в 2048 — от верха): 40 б/с вниз под 30° по диагонали и пике 42 б/с
            new Segment(
                27,
                "elytra40",
                d * 0.866,
                -0.5,
                d * 0.866,
                40.0,
                cubicWorld() ? -4000 : top,
                segTicks,
                -45,
                30),
            new Segment(28, "dive42", 0, -1, 0, 42.0, cubicWorld() ? -4000 : top, segTicks, -45, 80) };
        // C6: physics — проверка движения до отрезков; одна она — без отрезков полёта
        boolean physicsOnly = filter.remove("physics") && filter.isEmpty();
        if (physicsOnly || SelfTest.property("segments", "")
            .contains("physics")) {
            String[] hs = SelfTest.property("physicsHeights", cubicWorld() ? "5000,500,-5000" : "500,-500")
                .split(",");
            int[] heights = new int[hs.length];
            for (int i = 0; i < hs.length; i++) {
                heights[i] = Integer.parseInt(hs[i].trim());
            }
            physics = new MovePhysics(report, serverTasks, heights, cubicWorld() ? "cubic" : "fixed");
        }
        for (Segment s : all) {
            // По умолчанию — прежние 10 отрезков; стоянки для снимков только по явному выбору
            if (!physicsOnly && (filter.isEmpty() && s.index < 10 || filter.contains(s.name))) {
                segments.add(s);
            }
        }
        this.serverLoads = new AtomicIntegerArray(all.length * 2);
        this.clientLoads = new AtomicIntegerArray(all.length * 2);
    }

    private static int verticalTicks(double distance, double speed, int maxTicks) {
        int t = (int) Math.ceil(distance / speed * 20);
        return maxTicks > 0 ? Math.min(t, maxTicks) : t;
    }

    /** Pre-init: тип мира ehbench2048 с высотой из свойств; flightWorld=cubic — «Корни ∞» (C5) */
    public static void registerWorldType() {
        if (cubicWorld()) {
            worldType = RootsCubicWorldType.register();
            return;
        }
        int min = Integer.parseInt(SelfTest.property("flightMinY", "-1024"));
        int max = Integer.parseInt(SelfTest.property("flightMaxY", "1023"));
        worldType = RootsWorldType.register(min, max);
    }

    /** C5: стенд летает в кубическом мире «Корни ∞» */
    static boolean cubicWorld() {
        return "cubic".equals(SelfTest.property("flightWorld", "fixed"));
    }

    /** Блок без подгрузки кубов сервера (диагностика) */
    private static net.minecraft.block.Block blockAt(World w, int x, int y, int z) {
        return YBounds.isCubic(w) ? CubicWorlds.peekBlock(w, x, y, z) : w.getBlock(x, y, z);
    }

    /** Байт массивов секций (кубов) в мире: сервер или клиент; оценка памяти данных */
    private static long dataBytes(World w, int cx, int cz, int radius) {
        if (w == null) {
            return 0;
        }
        Object cubic = ((ICubicWorld) w).eh$cubic();
        if (cubic instanceof CubicWorld) {
            long n = 0;
            for (Object o : ((WorldServer) w).theChunkProviderServer.loadedChunks) {
                CubicColumn col = (CubicColumn) ((ICubicChunk) o).eh$cubic();
                if (col != null) {
                    for (Cube c : col.cubeList()) {
                        n += Cube.storageBytes(c.storage());
                    }
                }
            }
            return n;
        }
        if (cubic instanceof ClientCubicWorld) {
            return ((ClientCubicWorld) cubic).dataBytes();
        }
        long n = 0;
        if (w instanceof WorldServer) {
            for (Object o : ((WorldServer) w).theChunkProviderServer.loadedChunks) {
                for (net.minecraft.world.chunk.storage.ExtendedBlockStorage s : ((Chunk) o).getBlockStorageArray()) {
                    n += Cube.storageBytes(s);
                }
            }
            return n;
        }
        for (int x = cx - radius; x <= cx + radius; x++) {
            for (int z = cz - radius; z <= cz + radius; z++) {
                Chunk c = w.getChunkProvider()
                    .provideChunk(x, z);
                if (c == null || c.isEmpty()) {
                    continue;
                }
                for (net.minecraft.world.chunk.storage.ExtendedBlockStorage s : c.getBlockStorageArray()) {
                    n += Cube.storageBytes(s);
                }
            }
        }
        return n;
    }

    static void start(SelfTest report) {
        Minecraft mc = Minecraft.getMinecraft();
        mc.gameSettings.pauseOnLostFocus = false;
        FlightBench bench = new FlightBench(report);
        RenderStats.trackHoles = true;
        bench.applyVariants(mc);
        FMLCommonHandler.instance()
            .bus()
            .register(bench);
        MinecraftForge.EVENT_BUS.register(bench);
    }

    /** Варианты замера: ускорения генерации и настройки клиента */
    private void applyVariants(Minecraft mc) {
        String pregen = SelfTest.property("pregen", "");
        if (!pregen.isEmpty()) {
            EhConfig.pregenAhead = Boolean.parseBoolean(pregen);
        }
        String threads = SelfTest.property("terrainThreads", "");
        if (!threads.isEmpty()) {
            EhConfig.terrainThreads = Integer.parseInt(threads);
        }
        // C6: мобы «Корней ∞» по биому (сценарий спавна)
        io.github.extendedheight.selftest.bench2048.RootsCubicGenerator.spawnMobs = Boolean
            .parseBoolean(SelfTest.property("mobs", "false"));
        String viewFirst = SelfTest.property("viewFirst", "");
        if (!viewFirst.isEmpty()) {
            EhConfig.viewFirst = Boolean.parseBoolean(viewFirst);
        }
        String light = SelfTest.property("lightEngine", "");
        if (!light.isEmpty()) {
            EhConfig.batchedEmitterLight = "batched".equals(light);
        }
        // Без звука: OpenAL падал посреди прогона (куча 6 ГиБ), замеру звук не нужен
        mc.gameSettings.setSoundLevel(SoundCategory.MASTER, 0.0F);
        mc.gameSettings.renderDistanceChunks = viewDistance;
        // Яркость на максимум: на снимках видно мир под навесами корней
        mc.gameSettings.gammaSetting = 1.0F;
        mc.gameSettings.limitFramerate = Integer.parseInt(SelfTest.property("fpsLimit", "260"));
        mc.gameSettings.enableVsync = Boolean.parseBoolean(SelfTest.property("vsync", "false"));
        Display.setVSyncEnabled(mc.gameSettings.enableVsync);
        StringBuilder names = new StringBuilder();
        for (Segment s : segments) {
            names.append(' ')
                .append(s.name)
                .append('(')
                .append(s.moveTicks / 20)
                .append("s)");
        }
        report.info(
            String.format(
                Locale.ROOT,
                "flight: world type %s %d..%d (%d sections), seed %d, view distance %d, pregen %s, light %s, profiler %s, view first %s, terrain threads %d",
                worldType == null ? "MISSING" : worldType.getWorldTypeName(),
                minY,
                maxY,
                sectionCount,
                seed,
                viewDistance,
                EhConfig.pregenAhead ? "ON" : "off",
                EhConfig.batchedEmitterLight ? "batched" : "vanilla",
                MixinPlugin.profileWorldgen() ? "ON" : "off",
                EhConfig.viewFirst ? "ON" : "off",
                TerrainPool.configuredThreads()));
        report.info(
            String.format(
                Locale.ROOT,
                "flight: warm %d s, segments%s; fps limit %d, vsync %s, max heap %d MB, java %s",
                warmTicks / 20,
                names,
                mc.gameSettings.limitFramerate,
                mc.gameSettings.enableVsync,
                Runtime.getRuntime()
                    .maxMemory() >> 20,
                System.getProperty("java.version")));
    }

    // ---- серверный поток ----

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        MinecraftServer server = MinecraftServer.getServer();
        if (event.phase == TickEvent.Phase.START) {
            tickStart = System.nanoTime();
            tickStartShared = tickStart;
            inTick = true;
            if (phaseTag != serverTagAtStart && phaseTag % 2 == 1) {
                // C6: спавн считается с начала движения отрезка (отчёт — тиком позже)
                SpawnTiming.reset();
            }
            serverTagAtStart = phaseTag;
            spawnNanosAtStart = SpawnTiming.nanos;
            cubicNanosAtStart = cubicTickNanos(server);
            loadsThisTick.set(0);
            if (MixinPlugin.profileWorldgen() && serverTagAtStart >= 0) {
                stagesAtStart = GenProfiler.snapshot();
            }
            // Сквозь камень: иначе сервер вернёт игрока назад («moved wrongly» по столкновению)
            if (server != null) {
                for (Object o : server.getConfigurationManager().playerEntityList) {
                    EntityPlayerMP p = (EntityPlayerMP) o;
                    p.noClip = state == State.WARM || state == State.MOVE || state == State.PHYSICS;
                    p.capabilities.isFlying = true;
                }
            }
            return;
        }
        inTick = false;
        serverTickCount.incrementAndGet();
        // Телепорт стенда — прыжок пакетом движения: ваниль выгрузит старый чанк вместе с игроком, переносим сразу
        if (server != null) {
            for (Object o : server.getConfigurationManager().playerEntityList) {
                EntityPlayerMP p = (EntityPlayerMP) o;
                if (p.addedToChunk && (p.chunkCoordX != MathHelper.floor_double(p.posX / 16.0D)
                    || p.chunkCoordZ != MathHelper.floor_double(p.posZ / 16.0D))) {
                    p.worldObj.updateEntityWithOptionalForce(p, false);
                }
            }
        }
        Runnable task;
        while ((task = serverTasks.poll()) != null) {
            task.run();
        }
        if (server != null && !server.getConfigurationManager().playerEntityList.isEmpty()) {
            EntityPlayerMP p = (EntityPlayerMP) server.getConfigurationManager().playerEntityList.get(0);
            serverX = p.posX;
            serverY = p.posY;
            serverZ = p.posZ;
            serverHasPlayer = true;
        }
        int tag = serverTagAtStart;
        if (tag < 0) {
            return;
        }
        double ms = (System.nanoTime() - tickStart) / 1e6;
        int loads = loadsThisTick.get();
        serverTicks.add(new double[] { tag, ms, serverX, serverY, serverZ, loads });
        if (tag == BAND_TAG) {
            bandProbe(server);
        }
        if (tag >= FAST_TAG0) {
            fastProbeServer(server, tag);
        }
        if (ms > 100 && longTickCount.incrementAndGet() <= MAX_LONG_TICKS) {
            // Длинный тик: собственное время этапов профайлера за этот тик
            StringBuilder sb = new StringBuilder(
                String.format(
                    Locale.ROOT,
                    "%s %s %.1f ms, chunk loads %d, y %.0f:",
                    segmentName(tag),
                    tag % 2 == 1 ? "move" : "warm",
                    ms,
                    loads,
                    serverY));
            // C6: из чего тик — кубы, спавн
            sb.append(
                String.format(
                    Locale.ROOT,
                    " cubes=%.1f spawn=%.1f",
                    (cubicTickNanos(server) - cubicNanosAtStart) / 1e6,
                    (SpawnTiming.nanos - spawnNanosAtStart) / 1e6));
            if (stagesAtStart != null) {
                long[][] now = GenProfiler.snapshot();
                GenProfiler.Stage[] stages = GenProfiler.Stage.values();
                for (int i = 0; i < stages.length; i++) {
                    double d = (now[i][0] - stagesAtStart[i][0]) / 1e6;
                    long c = now[i][1] - stagesAtStart[i][1];
                    if (d >= 0.5) {
                        sb.append(String.format(Locale.ROOT, " %s=%.1f(%d)", stages[i].name(), d, c));
                    }
                }
            }
            longTicks.add(sb.toString());
        }
    }

    private long spawnNanosAtStart, cubicNanosAtStart;

    /** Метка движения отрезка band */
    private static final int BAND_TAG = 23 * 2 + 1;
    /**
     * Отрезок band по тикам: {y, нет у игрока рядом, нет под игроком, колонок без populate рядом, очередь, мс кубов}
     */
    private final ConcurrentLinkedQueue<double[]> bandTicks = new ConcurrentLinkedQueue<>();

    /** Отрезок band: что рядом с игроком ещё не дошло до клиента (поток сервера) */
    private void bandProbe(MinecraftServer server) {
        WorldServer sw = server == null ? null : server.worldServerForDimension(0);
        Object sc = sw == null ? null : ((ICubicWorld) sw).eh$cubic();
        if (!(sc instanceof CubicWorld) || server.getConfigurationManager().playerEntityList.isEmpty()) {
            return;
        }
        CubicWorld cw = (CubicWorld) sc;
        EntityPlayerMP p = (EntityPlayerMP) server.getConfigurationManager().playerEntityList.get(0);
        int pcx = MathHelper.floor_double(p.posX) >> 4, pcz = MathHelper.floor_double(p.posZ) >> 4;
        int unpop = 0;
        for (int cx = pcx - 2; cx <= pcx + 2; cx++) {
            for (int cz = pcz - 2; cz <= pcz + 2; cz++) {
                CubicColumn col = cw.peekColumn(cx, cz);
                unpop += col == null || !col.chunk.isTerrainPopulated ? 1 : 0;
            }
        }
        bandTicks.add(
            new double[] { p.posY, cw.players.unsentNear(p, 2, -2, 2), cw.players.unsentNear(p, 0, -2, -1), unpop,
                cw.populateQueue(), (cubicTickNanos(server) - cubicNanosAtStart) / 1e6 });
    }

    /** Отрезок band: пустота около игрока при спуске сквозь y 255 */
    private void bandReport(String p) {
        double crossNear = -1, crossUnder = -1, crossUnpop = -1, maxNear = 0, maxQueue = 0, maxCubes = 0;
        int emptyUnder = 0, nearAfter = 0, nearBefore = 0, fillTick = -1, i = 0, crossTick = -1;
        for (double[] b : bandTicks) {
            if (crossTick < 0 && b[0] < 256) {
                crossTick = i;
                crossNear = b[1];
                crossUnder = b[2];
                crossUnpop = b[3];
            }
            if (b[0] < 256) {
                emptyUnder += b[2] > 0 ? 1 : 0;
                nearAfter += b[1] > 0 ? 1 : 0;
                if (fillTick < 0 && b[1] == 0) {
                    fillTick = i - crossTick;
                }
            } else if (b[0] < 320) {
                nearBefore += b[1] > 0 ? 1 : 0;
            }
            maxNear = Math.max(maxNear, b[1]);
            maxQueue = Math.max(maxQueue, b[4]);
            maxCubes = Math.max(maxCubes, b[5]);
            i++;
        }
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%swindow cross255_near_unsent=%.0f cross255_under_unsent=%.0f cross255_unpopulated_near=%.0f "
                    + "near_full_after_cross_s=%.2f empty_under_s=%.2f near_unsent_below255_s=%.2f near_unsent_256_320_s=%.2f "
                    + "max_near_unsent=%.0f max_populate_queue=%.0f max_cubes_tick_ms=%.1f ticks=%d",
                p,
                crossNear,
                crossUnder,
                crossUnpop,
                fillTick < 0 ? -1 : fillTick / 20.0,
                emptyUnder / 20.0,
                nearAfter / 20.0,
                nearBefore / 20.0,
                maxNear,
                maxQueue,
                maxCubes,
                i));
    }

    /** Первая метка отрезков элитр (elytra40, dive42) */
    private static final int FAST_TAG0 = 27 * 2;
    /**
     * Элитры по тикам: {метка, 0 — сервер, не отправлено ±2, ±4, не создано ±2, в пути КБ} или {метка, 1, нет ±2, ±4}
     */
    private final ConcurrentLinkedQueue<double[]> fastTicks = new ConcurrentLinkedQueue<>();

    /** Элитры, сервер: кубы рядом без отправки и без генерации, байты в пути */
    private void fastProbeServer(MinecraftServer server, int tag) {
        WorldServer sw = server == null ? null : server.worldServerForDimension(0);
        Object sc = sw == null ? null : ((ICubicWorld) sw).eh$cubic();
        if (!(sc instanceof CubicWorld) || server.getConfigurationManager().playerEntityList.isEmpty()) {
            return;
        }
        CubicWorld cw = (CubicWorld) sc;
        EntityPlayerMP p = (EntityPlayerMP) server.getConfigurationManager().playerEntityList.get(0);
        int pcx = MathHelper.floor_double(p.posX) >> 4, pcy = MathHelper.floor_double(p.posY) >> 4,
            pcz = MathHelper.floor_double(p.posZ) >> 4;
        int absent = 0;
        for (int cx = pcx - 2; cx <= pcx + 2; cx++) {
            for (int cy = pcy - 2; cy <= pcy + 2; cy++) {
                for (int cz = pcz - 2; cz <= pcz + 2; cz++) {
                    absent += cw.peekCube(cx, cy, cz) == null ? 1 : 0;
                }
            }
        }
        fastTicks.add(
            new double[] { tag, 0, cw.players.unsentNear(p, 2, -2, 2), cw.players.unsentNear(p, 4, -4, 4), absent,
                cw.players.inFlight(p) / 1024.0 });
    }

    /** Элитры, клиент: кубы рядом, которых у клиента нет */
    private void fastProbeClient(Minecraft mc, int tag) {
        Object cc = ((ICubicWorld) mc.theWorld).eh$cubic();
        if (cc == null) {
            return;
        }
        int pcx = MathHelper.floor_double(mc.thePlayer.posX) >> 4,
            pcy = MathHelper.floor_double(mc.thePlayer.posY) >> 4,
            pcz = MathHelper.floor_double(mc.thePlayer.posZ) >> 4;
        int miss2 = 0, miss4 = 0;
        for (int cx = -4; cx <= 4; cx++) {
            for (int cy = -4; cy <= 4; cy++) {
                for (int cz = -4; cz <= 4; cz++) {
                    if (CubicHooks.clientCube(cc, pcx + cx, pcy + cy, pcz + cz) == 0) {
                        miss4++;
                        if (Math.abs(cx) <= 2 && Math.abs(cy) <= 2 && Math.abs(cz) <= 2) {
                            miss2++;
                        }
                    }
                }
            }
        }
        fastTicks.add(new double[] { tag, 1, miss2, miss4 });
    }

    /** Элитры: итог по отрезку — средние, максимумы и доля тиков с нехваткой рядом */
    private void fastReport(String p, int tag) {
        double[] sum = new double[6], max = new double[6];
        int ns = 0, nc = 0, clientWith2 = 0, serverWith2 = 0, absentWith = 0;
        for (double[] f : fastTicks) {
            if ((int) f[0] != tag) {
                continue;
            }
            int base = f[1] == 0 ? 0 : 4;
            for (int i = 2; i < f.length; i++) {
                sum[base + i - 2] += f[i];
                max[base + i - 2] = Math.max(max[base + i - 2], f[i]);
            }
            if (f[1] == 0) {
                ns++;
                serverWith2 += f[2] > 0 ? 1 : 0;
                absentWith += f[4] > 0 ? 1 : 0;
            } else {
                nc++;
                clientWith2 += f[2] > 0 ? 1 : 0;
            }
        }
        ns = Math.max(1, ns);
        nc = Math.max(1, nc);
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%snear client_missing32 mean=%.1f max=%.0f ticks_with=%.1f%% client_missing64 mean=%.1f max=%.0f"
                    + " | server_unsent32 mean=%.1f max=%.0f ticks_with=%.1f%% unsent64 mean=%.1f max=%.0f"
                    + " not_generated32 mean=%.1f max=%.0f ticks_with=%.1f%% in_flight_kb mean=%.0f max=%.0f",
                p,
                sum[4] / nc,
                max[4],
                100.0 * clientWith2 / nc,
                sum[5] / nc,
                max[5],
                sum[0] / ns,
                max[0],
                100.0 * serverWith2 / ns,
                sum[1] / ns,
                max[1],
                sum[2] / ns,
                max[2],
                100.0 * absentWith / ns,
                sum[3] / ns,
                max[3]));
    }

    /** Время тика кубов и тиков блоков кубического мира (0 — мир не кубический) */
    private static long cubicTickNanos(MinecraftServer server) {
        WorldServer sw = server == null ? null : server.worldServerForDimension(0);
        Object sc = sw == null ? null : ((ICubicWorld) sw).eh$cubic();
        return sc instanceof CubicWorld ? ((CubicWorld) sc).tickNanos + ((CubicWorld) sc).updates.nanos : 0;
    }

    @SubscribeEvent
    public void onChunkLoad(ChunkEvent.Load event) {
        int tag = phaseTag;
        if (event.world.provider.dimensionId != 0) {
            return;
        }
        if (event.world.isRemote) {
            clientLoadsTotal.incrementAndGet();
            if (tag >= 0) {
                clientLoads.incrementAndGet(tag);
            }
            // Пришёл чанк из поля зрения: задержка от входа в дальность
            double[] p = viewPending
                .remove(ChunkCoordIntPair.chunkXZ2Int(event.getChunk().xPosition, event.getChunk().zPosition));
            if (p != null) {
                viewLatency.add(new double[] { viewTag, p[1], (System.nanoTime() - p[0]) / 1e6, 0 });
            }
        } else {
            loadsThisTick.incrementAndGet();
            serverLoadsTotal.incrementAndGet();
            if (tag >= 0) {
                serverLoads.incrementAndGet(tag);
            }
        }
    }

    // ---- клиентский поток ----

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START) {
            return;
        }
        long now = System.nanoTime();
        int tag = phaseTag;
        // Пересборки рендер-чанков за прошлый кадр (счётчик ванили)
        int built = WorldRenderer.chunksUpdated;
        // Счётчик обнуляется раз в секунду вместе с FPS
        int delta = built >= lastBuilt ? built - lastBuilt : built;
        long rebuild = RenderStats.rebuildNanos;
        long calls = RenderStats.updateCalls;
        // Кадр с записью снимка экрана (PNG на диск) в замер не идёт
        if (lastFrame != 0 && tag >= 0 && !screenshotFrame) {
            frames.add(
                new double[] { tag, (now - lastFrame) / 1e6, delta, (rebuild - lastRebuild) / 1e6, RenderStats.holes,
                    RenderStats.nearestHole, calls - lastCalls });
        }
        lastCalls = calls;
        screenshotFrame = false;
        lastFrame = now;
        lastBuilt = built;
        lastRebuild = rebuild;
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (done) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (event.phase == TickEvent.Phase.START) {
            // Позиция до обновления игрока: пакет движения этого тика несёт её на сервер
            if ((state == State.WARM || state == State.MOVE) && mc.thePlayer != null
                && !(hoverTp && "hover".equals(segments.get(segIndex).name))) {
                Segment s = segments.get(segIndex);
                int t = state == State.MOVE ? moveTick : 0;
                place(mc.thePlayer, s.x(t), s.y(t), s.z(t), yawAt(s, t), pitchAt(s, t));
            }
            return;
        }
        ticks++;
        stateTicks++;
        if (mc.gameSettings.renderDistanceChunks != viewDistance || mc.gameSettings.limitFramerate != fpsLimit) {
            // Сборка с модами (копия gtnh) после входа возвращает настройки из options.txt: держим настройки стенда
            report.info(
                "flight: render distance / fps limit were reset to " + mc.gameSettings.renderDistanceChunks
                    + " / "
                    + mc.gameSettings.limitFramerate
                    + " by another mod, set back to "
                    + viewDistance
                    + " / "
                    + fpsLimit);
            boolean distance = mc.gameSettings.renderDistanceChunks != viewDistance;
            mc.gameSettings.renderDistanceChunks = viewDistance;
            mc.gameSettings.limitFramerate = fpsLimit;
            mc.gameSettings.gammaSetting = 1.0F;
            if (distance && mc.thePlayer != null) {
                mc.gameSettings.sendSettingsToServer();
            }
        }
        // Меню паузы (окно без фокуса) останавливает встроенный сервер: стенд его закрывает
        // Настройки из options.txt после входа возвращают паузу без фокуса: держим её выключенной
        mc.gameSettings.pauseOnLostFocus = false;
        if ((state == State.WAIT_WORLD || state == State.WARM || state == State.MOVE)
            && mc.currentScreen instanceof net.minecraft.client.gui.GuiIngameMenu) {
            mc.displayGuiScreen(null);
        }
        try {
            if ((state == State.WARM || state == State.MOVE) && mc.thePlayer != null && mc.theWorld != null) {
                trackView(mc);
                if (phaseTag >= FAST_TAG0) {
                    fastProbeClient(mc, phaseTag);
                }
            }
            step(mc);
        } catch (Throwable t) {
            ExtendedHeightMod.LOG.error("Flight bench crashed in state {}", state, t);
            report.check("flight " + state + " without exception", false, t);
            finish(mc);
        }
    }

    /** Стоянка: камера поворачивается на 60° каждые 5 с — снимки разных сторон */
    private static float yawAt(Segment s, int t) {
        // Отрезки точности: половины «до» и «после» повторяют одни и те же виды
        int k = isPrecision(s) ? t % (s.moveTicks / 2) : t;
        return s.speed == 0 ? s.yaw + 60 * (k / 100) : s.yaw;
    }

    /** Отрезки проверки точности float на больших |y| */
    private static boolean isPrecision(Segment s) {
        return s.index >= 24 && s.index <= 26;
    }

    /** Ванильная сборка секций вкл/выкл с пересозданием рендереров */
    private void setVanillaClip(Minecraft mc, boolean on) {
        if (RenderStats.cubicVanillaClip != on) {
            RenderStats.cubicVanillaClip = on;
            mc.renderGlobal.loadRenderers();
        }
        report.info("flight precision: vanilla section y " + on);
    }

    /** Стоянка точности: середина — правка вкл; последние 5 с каждой половины — 3-е лицо и рамка сущностей */
    private void precisionStep(Minecraft mc, Segment s) {
        int half = s.moveTicks / 2;
        // Окно без фокуса открывает меню паузы — снимок закрыт им
        mc.gameSettings.pauseOnLostFocus = false;
        if (mc.currentScreen != null) {
            mc.displayGuiScreen(null);
        }
        if (s.speed == 0 && moveTick == half) {
            setVanillaClip(mc, false);
        }
        boolean third = s.speed == 0 && moveTick % half >= half - 100 && moveTick < s.moveTicks;
        mc.gameSettings.thirdPersonView = third ? 1 : 0;
        RenderManager.debugBoundingBox = third;
    }

    /** Стоянка: после первых 5 с камера смотрит чуть вниз */
    private static float pitchAt(Segment s, int t) {
        return s.speed == 0 && t >= 100 ? 25 : s.pitch;
    }

    private static void place(EntityClientPlayerMP p, double x, double y, double z, float yaw, float pitch) {
        p.noClip = true;
        p.capabilities.isFlying = true;
        p.onGround = false;
        p.motionX = p.motionY = p.motionZ = 0;
        p.fallDistance = 0;
        p.setPositionAndRotation(x, y, z, yaw, pitch);
        p.prevPosX = p.lastTickPosX = x;
        p.prevPosY = p.lastTickPosY = y;
        p.prevPosZ = p.lastTickPosZ = z;
    }

    /** Чанки, вошедшие в дальность прорисовки: время входа и направление относительно взгляда */
    private void trackView(Minecraft mc) {
        int tag = phaseTag;
        if (tag != viewTag) {
            // Новая фаза: не пришедшие в прошлой — «не пришли»; новая область — учёт заново
            flushView();
            if (tag >= 0 && tag % 2 == 0) {
                viewSeen.clear();
            }
            viewTag = tag;
        }
        if (tag < 0) {
            return;
        }
        EntityClientPlayerMP p = mc.thePlayer;
        long now = System.nanoTime();
        int pcx = MathHelper.floor_double(p.posX) >> 4, pcz = MathHelper.floor_double(p.posZ) >> 4;
        double yaw = Math.toRadians(p.rotationYaw);
        double lx = -Math.sin(yaw), lz = Math.cos(yaw);
        for (int cx = pcx - viewDistance; cx <= pcx + viewDistance; cx++) {
            for (int cz = pcz - viewDistance; cz <= pcz + viewDistance; cz++) {
                long key = ChunkCoordIntPair.chunkXZ2Int(cx, cz);
                if (!viewSeen.add(key) || !mc.theWorld.getChunkProvider()
                    .provideChunk(cx, cz)
                    .isEmpty()) {
                    continue;
                }
                double vx = cx * 16 + 8 - p.posX, vz = cz * 16 + 8 - p.posZ;
                double d = Math.sqrt(vx * vx + vz * vz);
                double cos = d > 0 ? (vx * lx + vz * lz) / d : 1;
                // Ближе чанка — «рядом»; впереди до 60°, сзади дальше 120°
                int cls = d < 16 ? 0 : cos >= 0.5 ? 1 : cos > -0.5 ? 2 : 3;
                viewPending.put(key, new double[] { now, cls });
            }
        }
    }

    /** Не пришедшие к концу фазы: задержка — до этого момента, с пометкой */
    private void flushView() {
        long now = System.nanoTime();
        for (double[] v : viewPending.values()) {
            viewLatency.add(new double[] { viewTag, v[1], (now - v[0]) / 1e6, 1 });
        }
        viewPending.clear();
    }

    /** Задержка прихода чанков фазы по направлениям: от входа в дальность до прихода клиенту, мс */
    private void viewReport(String p, int tag, String phase) {
        for (int c = 0; c < VIEW_CLASSES.length; c++) {
            List<Double> arrived = new ArrayList<>();
            int n = 0, in1 = 0, in3 = 0;
            for (double[] v : viewLatency) {
                if ((int) v[0] != tag || (int) v[1] != c) {
                    continue;
                }
                n++;
                if (v[3] == 0) {
                    arrived.add(v[2]);
                    in1 += v[2] <= 1000 ? 1 : 0;
                    in3 += v[2] <= 3000 ? 1 : 0;
                }
            }
            if (n == 0) {
                continue;
            }
            double[] a = new double[arrived.size()];
            double sum = 0;
            for (int i = 0; i < a.length; i++) {
                a[i] = arrived.get(i);
                sum += a[i];
            }
            Arrays.sort(a);
            report.benchLine(
                String.format(
                    Locale.ROOT,
                    "%sview_%s_%s n=%d arrived=%d p50=%.0f p90=%.0f max=%.0f mean=%.0f within1s=%.0f%% within3s=%.0f%%",
                    p,
                    phase,
                    VIEW_CLASSES[c],
                    n,
                    a.length,
                    a.length > 0 ? a[a.length / 2] : -1,
                    a.length > 0 ? a[(int) (a.length * 0.9)] : -1,
                    a.length > 0 ? a[a.length - 1] : -1,
                    a.length > 0 ? sum / a.length : -1,
                    100.0 * in1 / n,
                    100.0 * in3 / n));
        }
    }

    private void step(Minecraft mc) {
        switch (state) {
            case WAIT_MENU:
                if (mc.currentScreen == null || ticks < 20) {
                    return;
                }
                if (worldType == null) {
                    report.check("flight: world type ehbench2048 registered", false, "null");
                    finish(mc);
                    return;
                }
                // Сборки с Angelica перечитывают настройки после старта: дальность, яркость и F3 ещё раз перед миром
                mc.gameSettings.renderDistanceChunks = viewDistance;
                mc.gameSettings.gammaSetting = 1.0F;
                mc.gameSettings.showDebugInfo = false;
                report.info(
                    "flight: opening a creative " + worldType.getWorldTypeName()
                        + " world, render distance "
                        + mc.gameSettings.renderDistanceChunks);
                // До вызова: он ждёт запуска сервера вместе с подготовкой спавна
                launchNanos = System.nanoTime();
                mc.launchIntegratedServer(
                    "eh-flight-" + System.currentTimeMillis(),
                    "eh-flight",
                    new WorldSettings(seed, WorldSettings.GameType.CREATIVE, false, false, worldType));
                report.info(
                    String.format(
                        Locale.ROOT,
                        "flight spawn: integrated server started (spawn area prepared) in %.1f s",
                        (System.nanoTime() - launchNanos) / 1e9));
                setState(State.WAIT_WORLD);
                return;
            case WAIT_WORLD:
                if (stateTicks > WORLD_TIMEOUT_TICKS) {
                    report.check("flight: world loaded within 300 s", false, "timeout");
                    finish(mc);
                    return;
                }
                if (mc.theWorld == null || mc.thePlayer == null
                    || mc.getIntegratedServer() == null
                    || !serverHasPlayer) {
                    return;
                }
                if (ticksAtJoin < 0) {
                    // Подготовка области спавна идёт до входа игрока: её длительность — отдельный замер
                    joinNanos = System.nanoTime();
                    ticksAtJoin = serverTickCount.get();
                    report.info(
                        String.format(
                            Locale.ROOT,
                            "flight spawn: player joined %.1f s after launch, server chunks %d",
                            (joinNanos - launchNanos) / 1e9,
                            serverChunks(mc)));
                    stateTicks = 0;
                }
                int clientChunks = mc.theWorld.getChunkProvider()
                    .getLoadedChunkCount();
                boolean ready = stateTicks >= SETTLE_TICKS && clientChunks >= READY_CLIENT_CHUNKS
                    && serverTickCount.get() - ticksAtJoin >= READY_SERVER_TICKS;
                if (stateTicks % 100 == 0 && stateTicks > 0) {
                    diag(mc, "spawn wait " + stateTicks / 20 + "s");
                }
                if (!ready && stateTicks < readyTimeoutTicks) {
                    return;
                }
                report.benchLine(
                    String.format(
                        Locale.ROOT,
                        "flight spawn ready join_s=%.1f ready_after_join_s=%.1f ready=%d server_ticks=%d server_chunks=%d client_chunks=%d",
                        (joinNanos - launchNanos) / 1e9,
                        (System.nanoTime() - joinNanos) / 1e9,
                        ready ? 1 : 0,
                        serverTickCount.get() - ticksAtJoin,
                        serverChunks(mc),
                        clientChunks));
                diag(mc, "spawn ready");
                report.check("flight: world loaded, player in the world", true, null);
                report.info(
                    "flight: client world range " + ExtendedHeight.getRange(mc.theWorld)
                        + ", server view distance "
                        + mc.getIntegratedServer()
                            .getConfigurationManager()
                            .getViewDistance());
                if (physics != null) {
                    setState(State.PHYSICS);
                    return;
                }
                if (segments.isEmpty()) {
                    report.check("flight: segments selected", false, "none");
                    finish(mc);
                    return;
                }
                beginSegment(mc, 0);
                return;
            case PHYSICS:
                physics.step(mc);
                if (!physics.done) {
                    return;
                }
                if (segments.isEmpty()) {
                    flush(mc);
                } else {
                    beginSegment(mc, 0);
                }
                return;
            case WARM:
                Segment warm = segments.get(segIndex);
                if (stateTicks == warmTicks / 2
                    && (warm.speed == 0 && !"hover".equals(warm.name) || warm.index >= 21)) {
                    // Камера не в камне: ближайший по высоте воздух вокруг точки старта
                    warm.yShift = airShift(mc.theWorld, warm.startX, warm.startY, warm.startZ);
                    // Полдень: цвет неба и тумана одинаков между прогонами
                    serverTasks.add(
                        () -> MinecraftServer.getServer()
                            .worldServerForDimension(0)
                            .setWorldTime(6000));
                    report.info(String.format(Locale.ROOT, "flight %s: camera y %.1f", warm.name, warm.y(0)));
                }
                if (stateTicks < warmTicks) {
                    return;
                }
                diag(mc, segments.get(segIndex).name + " warm end");
                stagesAtMove = GenProfiler.snapshot();
                RenderStats.profileReset();
                cpuAtMove = new long[] { processCpu(), mainThreadCpu(), System.nanoTime(), RenderStats.deferred };
                marksAtMove = new long[] { RenderStats.markColumn, RenderStats.markSmall, RenderStats.dirtyColumn,
                    RenderStats.dirtySmall };
                cpuAtMoveSnap = cpuSnapshot();
                moveTick = 0;
                setState(State.MOVE);
                phaseTag = segments.get(segIndex).index * 2 + 1;
                chat(mc, "flight " + segments.get(segIndex).name + ": moving");
                return;
            case MOVE:
                moveTick++;
                Segment s = segments.get(segIndex);
                if (hoverTp && "hover".equals(s.name) && (moveTick == 100 || moveTick == 200)) {
                    // Сценарий /tp: 5 с режима наблюдателя, затем творческий
                    String mode = moveTick == 100 ? "spectator" : "creative";
                    serverTasks.add(() -> {
                        MinecraftServer srv = MinecraftServer.getServer();
                        EntityPlayerMP p = (EntityPlayerMP) srv.getConfigurationManager().playerEntityList.get(0);
                        srv.getCommandManager()
                            .executeCommand(srv, "gamemode " + mode + " " + p.getCommandSenderName());
                    });
                    report.info("flight hover: gamemode " + mode);
                }
                if (isPrecision(s)) {
                    precisionStep(mc, s);
                }
                if (moveTick % 100 == 0) {
                    diag(mc, s.name + " t=" + moveTick / 20 + "s");
                }
                if (moveTick == s.moveTicks / 2) {
                    // Середина отрезка: камера внутри мира, вертикальное окно рендера уже сдвигалось
                    screenshotFrame = true;
                    ScreenShotHelper.saveScreenshot(
                        mc.mcDataDir,
                        "flight-" + s.name + "-mid.png",
                        mc.displayWidth,
                        mc.displayHeight,
                        mc.getFramebuffer());
                }
                if (s.speed == 0 && moveTick % 100 == 90
                    || s.dy != 0 && (moveTick == s.moveTicks / 4 || moveTick == s.moveTicks * 3 / 4)) {
                    // Доп. снимки: стороны на стоянке, четверти вертикали
                    screenshotFrame = true;
                    ScreenShotHelper.saveScreenshot(
                        mc.mcDataDir,
                        "flight-" + s.name + "-t" + moveTick + ".png",
                        mc.displayWidth,
                        mc.displayHeight,
                        mc.getFramebuffer());
                }
                if (moveTick < s.moveTicks) {
                    return;
                }
                endSegment(mc, s);
                if (segIndex + 1 < segments.size()) {
                    beginSegment(mc, segIndex + 1);
                } else {
                    flush(mc);
                }
                return;
            case FLUSH:
                if (flushed || stateTicks > 2400) {
                    report.info(
                        String.format(Locale.ROOT, "flight: world saved before exit in %.1f s", stateTicks / 20.0));
                    finish(mc);
                }
                return;
            default:
        }
    }

    private void setState(State next) {
        state = next;
        stateTicks = 0;
    }

    private volatile boolean flushed;

    /** Сохранение мира в потоке сервера до выхода: выход потом не держит окно (сохранять почти нечего) */
    private void flush(Minecraft mc) {
        setState(State.FLUSH);
        phaseTag = -1;
        serverTasks.add(() -> {
            try {
                MinecraftServer server = MinecraftServer.getServer();
                server.getConfigurationManager()
                    .saveAllPlayerData();
                for (WorldServer ws : server.worldServers) {
                    ws.saveAllChunks(true, null);
                }
                // Очередь записи чанков на диск — тоже до выхода
                net.minecraft.world.storage.ThreadedFileIOBase.threadedIOInstance.waitForFinish();
            } catch (Exception e) {
                ExtendedHeightMod.LOG.error("Flight bench: world save before exit failed", e);
            }
            flushed = true;
        });
    }

    private void beginSegment(Minecraft mc, int i) {
        segIndex = i;
        Segment s = segments.get(i);
        if (hoverTp && "hover".equals(s.name)) {
            // Как /tp игрока: сервер переносит его по высоте над местом входа
            double tx = Double.parseDouble(SelfTest.property("hoverX", String.valueOf(mc.thePlayer.posX))),
                tz = mc.thePlayer.posZ, ty = s.startY;
            serverTasks.add(() -> {
                EntityPlayerMP p = (EntityPlayerMP) MinecraftServer.getServer()
                    .getConfigurationManager().playerEntityList.get(0);
                p.mountEntity(null);
                MinecraftServer.getServer()
                    .getCommandManager()
                    .executeCommand(MinecraftServer.getServer(), "gamemode survival " + p.getCommandSenderName());
                p.playerNetServerHandler.setPlayerLocation(tx, ty, tz, p.rotationYaw, p.rotationPitch);
            });
        } else {
            // Новая область: телепорт клиентского игрока, сервер следует по пакетам движения
            place(mc.thePlayer, s.startX, s.startY, s.startZ, s.yaw, s.pitch);
        }
        if (isPrecision(s) && s.speed == 0) {
            // Снимок «до»: секции собираются по-ванильному
            setVanillaClip(mc, true);
        }
        phaseTag = s.index * 2;
        cpuAtWarm = cpuSnapshot();
        setState(State.WARM);
        report.info(
            String.format(
                Locale.ROOT,
                "flight %s: start %.1f %.1f %.1f, speed %.1f b/s, %d s",
                s.name,
                s.startX,
                s.startY,
                s.startZ,
                s.speed,
                s.moveTicks / 20));
        chat(mc, "flight " + s.name + ": warm-up " + warmTicks / 20 + " s");
    }

    private double stallMs() {
        return inTick ? (System.nanoTime() - tickStartShared) / 1e6 : 0;
    }

    private static int serverChunks(Minecraft mc) {
        IntegratedServer server = mc.getIntegratedServer();
        WorldServer ws = server == null ? null : server.worldServerForDimension(0);
        return ws == null ? -1 : ws.theChunkProviderServer.getLoadedChunkCount();
    }

    /** Непустые блоки столбца и флаги чанка в точке игрока */
    private String column(World world, double px, double pz) {
        int x = (int) Math.floor(px), z = (int) Math.floor(pz);
        Chunk c = world.getChunkFromBlockCoords(x, z);
        int nonAir = 0;
        for (int y = minY; y <= maxY; y++) {
            if (blockAt(world, x, y, z) != Blocks.air) {
                nonAir++;
            }
        }
        int sections = 0;
        for (Object e : c.getBlockStorageArray()) {
            sections += e != null ? 1 : 0;
        }
        return String.format(
            Locale.ROOT,
            "column nonAir %d of %d, chunk empty %s terrainPop %s lightPop %s sendable %s sections %d",
            nonAir,
            maxY - minY + 1,
            c.isEmpty(),
            c.isTerrainPopulated,
            c.isLightPopulated,
            c.func_150802_k(),
            sections);
    }

    /** Диагностика: тики и зависание сервера, чанки сервера и клиента, столбец, рендер, пакеты */
    private void diag(Minecraft mc, String label) {
        StringBuilder packets = new StringBuilder();
        for (int i = 0; i < ExtPackets.NAMES.length; i++) {
            packets.append(ExtPackets.NAMES[i])
                .append(' ')
                .append(ExtPackets.SENT.get(i))
                .append('/')
                .append(ExtPackets.RECEIVED.get(i))
                .append("; ");
        }
        report.info(
            String.format(
                Locale.ROOT,
                "flight diag %s: server ticks %d, in tick %.0f ms, server chunks %d (loads %d), client chunks %d (loads %d), "
                    + "screen %s, client %.1f %.1f %.1f server %.1f %.1f %.1f",
                label,
                serverTickCount.get(),
                stallMs(),
                serverChunks(mc),
                serverLoadsTotal.get(),
                mc.theWorld.getChunkProvider()
                    .getLoadedChunkCount(),
                clientLoadsTotal.get(),
                mc.currentScreen == null ? "none"
                    : mc.currentScreen.getClass()
                        .getSimpleName(),
                mc.thePlayer.posX,
                mc.thePlayer.posY,
                mc.thePlayer.posZ,
                serverX,
                serverY,
                serverZ));
        report.info(
            "flight diag " + label
                + ": client "
                + column(mc.theWorld, mc.thePlayer.posX, mc.thePlayer.posZ)
                + "; "
                + mc.renderGlobal.getDebugInfoRenders()
                + "; ext packets sent/received "
                + packets);
        // Сервер: генератор и столбец под игроком; при зависании задача ждёт конца тика
        serverTasks.add(() -> {
            WorldServer ws = MinecraftServer.getServer()
                .worldServerForDimension(0);
            report.info(
                "flight diag " + label
                    + ": server provider "
                    + ws.theChunkProviderServer.currentChunkProvider.getClass()
                        .getSimpleName()
                    + ", type "
                    + ws.getWorldInfo()
                        .getTerrainType()
                        .getWorldTypeName()
                    + ", range "
                    + ExtendedHeight.getRange(ws)
                    + ", "
                    + column(ws, serverX, serverZ)
                    + ", player send queue "
                    + sendQueue(ws));
        });
    }

    /** Очередь чанков игрока к отправке: всего и сколько из них уже можно отправить */
    private static String sendQueue(WorldServer ws) {
        if (ws.playerEntities.isEmpty()) {
            return "-";
        }
        EntityPlayerMP p = (EntityPlayerMP) ws.playerEntities.get(0);
        int total = 0, loaded = 0, sendable = 0;
        for (Object o : p.loadedChunks) {
            ChunkCoordIntPair c = (ChunkCoordIntPair) o;
            total++;
            if (ws.theChunkProviderServer.chunkExists(c.chunkXPos, c.chunkZPos)) {
                loaded++;
                if (ws.getChunkFromChunkCoords(c.chunkXPos, c.chunkZPos)
                    .func_150802_k()) {
                    sendable++;
                }
            }
        }
        // Ваниль шлёт чанки из onUpdate игрока, а его зовёт только при загруженных чанках ±32 блока
        int x = (int) Math.floor(p.posX), z = (int) Math.floor(p.posZ);
        return total + " (loaded "
            + loaded
            + ", sendable "
            + sendable
            + "), player at "
            + x
            + " "
            + (int) Math.floor(p.posY)
            + " "
            + z
            + " area32 "
            + ws.checkChunksExist(x - 32, 0, z - 32, x + 32, 0, z + 32)
            + " inWorldList "
            + ws.loadedEntityList.contains(p)
            + " dead "
            + p.isDead
            + " addedToChunk "
            + p.addedToChunk;
    }

    private static void chat(Minecraft mc, String text) {
        if (mc.ingameGUI != null) {
            mc.ingameGUI.getChatGUI()
                .printChatMessage(new ChatComponentText(text));
        }
    }

    private String segmentName(int tag) {
        for (Segment s : segments) {
            if (s.index == tag / 2) {
                return s.name;
            }
        }
        return "?";
    }

    /** Итоги отрезка: тики, кадры, чанки, стоимость генерации, куча */
    private void endSegment(Minecraft mc, Segment s) {
        if (isPrecision(s)) {
            setVanillaClip(mc, false);
            mc.gameSettings.thirdPersonView = 0;
            RenderManager.debugBoundingBox = false;
        }
        int moveTag = s.index * 2 + 1, warmTag = s.index * 2;
        flushView();
        viewTag = -1;
        phaseTag = -1;
        long[][] stagesNow = GenProfiler.snapshot();
        List<double[]> moveTicks = ticksOf(moveTag);
        List<double[]> warmTicks = ticksOf(warmTag);
        totalsTicks.addAll(moveTicks);
        String p = "flight " + s.name + " ";
        double[] ms = column(moveTicks, 1);
        stats(p + "server_tick", ms);
        stats(p + "warm_tick", column(warmTicks, 1));
        overs(p + "server_ticks_over", ms);
        report.benchLine(String.format(Locale.ROOT, "%sserver_stall in_tick_ms=%.0f", p, stallMs()));
        stats(p + "client_frame", framesOf(moveTag));
        overs(p + "client_frames_over", framesOf(moveTag));
        rebuilds(p, moveTag, s.moveTicks / 20.0);
        holes(p, moveTag);
        if (moveTag == BAND_TAG) {
            bandReport(p);
        }
        if (moveTag >= FAST_TAG0) {
            fastReport(p, moveTag);
        }
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%smarks column=%d small=%d dirty_column=%d dirty_small=%d deferred=%d",
                p,
                RenderStats.markColumn - marksAtMove[0],
                RenderStats.markSmall - marksAtMove[1],
                RenderStats.dirtyColumn - marksAtMove[2],
                RenderStats.dirtySmall - marksAtMove[3],
                RenderStats.deferred - cpuAtMove[3]));
        long wall = System.nanoTime() - cpuAtMove[2];
        int nf = Math.max(1, framesOf(moveTag).length);
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%scpu process_pct_of_all_cores=%.1f process_cores=%.2f main_thread_ms_per_frame=%.3f main_thread_pct=%.1f",
                p,
                100.0 * (processCpu() - cpuAtMove[0])
                    / wall
                    / Runtime.getRuntime()
                        .availableProcessors(),
                (double) (processCpu() - cpuAtMove[0]) / wall,
                (mainThreadCpu() - cpuAtMove[1]) / 1e6 / nf,
                100.0 * (mainThreadCpu() - cpuAtMove[1]) / wall));
        if (RenderStats.FRAME_PROFILE) {
            report.benchLine(p + "profile " + RenderStats.profileTop(framesOf(moveTag).length, 40));
        }
        stats(p + "warm_frame", framesOf(warmTag));
        double seconds = s.moveTicks / 20.0;
        int gen = serverLoads.get(moveTag), recv = clientLoads.get(moveTag);
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%schunks gen=%d gen_per_s=%.1f recv=%d recv_per_s=%.1f seconds=%.0f warm_gen=%d warm_recv=%d",
                p,
                gen,
                gen / seconds,
                recv,
                recv / seconds,
                seconds,
                serverLoads.get(warmTag),
                clientLoads.get(warmTag)));
        long[] cpuEnd = cpuSnapshot();
        cpuReport(p, "warm", cpuAtWarm, cpuAtMoveSnap);
        cpuReport(p, "move", cpuAtMoveSnap, cpuEnd);
        viewReport(p, warmTag, "warm");
        viewReport(p, moveTag, "move");
        if (MixinPlugin.profileWorldgen() && stagesAtMove != null) {
            genCost(p, stagesAtMove, stagesNow, seconds);
        }
        // Расхождение клиента и сервера: сервер должен следовать за игроком
        double dist = Math
            .sqrt(sq(mc.thePlayer.posX - serverX) + sq(mc.thePlayer.posY - serverY) + sq(mc.thePlayer.posZ - serverZ));
        report.benchLine(String.format(Locale.ROOT, "%sfollow dist=%.1f move_ticks=%d", p, dist, moveTicks.size()));
        if (moveTicks.size() >= s.moveTicks / 5) {
            report.check(
                "flight " + s.name
                    + ": server player followed the client (within "
                    + (int) FOLLOW_TOLERANCE
                    + " blocks)",
                dist < FOLLOW_TOLERANCE,
                String.format(Locale.ROOT, "%.1f blocks", dist));
        } else {
            // Сервер стоит в длинном тике: это замер, а не сбой стенда
            report.info(
                String.format(
                    Locale.ROOT,
                    "flight %s: server STALLED (%d of %d ticks, in tick %.0f ms), follow not checked, distance %.0f",
                    s.name,
                    moveTicks.size(),
                    s.moveTicks,
                    stallMs(),
                    dist));
        }
        // Снимок экрана в конце отрезка: глазами проверить, что ландшафт нарисован
        ScreenShotHelper.saveScreenshot(
            mc.mcDataDir,
            "flight-" + s.name + ".png",
            mc.displayWidth,
            mc.displayHeight,
            mc.getFramebuffer());
        // Куча после сборки мусора: клиент и встроенный сервер в одной JVM
        System.gc();
        Runtime rt = Runtime.getRuntime();
        long used = (rt.totalMemory() - rt.freeMemory()) >> 20;
        IntegratedServer server = mc.getIntegratedServer();
        WorldServer ws = server == null ? null : server.worldServerForDimension(0);
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%sheap used_mb=%d max_mb=%d server_chunks=%d client_chunks=%d pregen_generated=%d pressure_ticks=%d",
                p,
                used,
                rt.maxMemory() >> 20,
                ws == null ? -1 : ws.theChunkProviderServer.getLoadedChunkCount(),
                mc.theWorld.getChunkProvider()
                    .getLoadedChunkCount(),
                PregenScheduler.generated(),
                PregenScheduler.pressureTicks()));
        // Данные блоков и света: сервер и клиент по отдельности (оценка по массивам)
        int pcx = MathHelper.floor_double(mc.thePlayer.posX) >> 4,
            pcz = MathHelper.floor_double(mc.thePlayer.posZ) >> 4;
        Object ccw = ((ICubicWorld) mc.theWorld).eh$cubic();
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%sdata_client client_mb=%.1f client_cubes=%d",
                p,
                dataBytes(mc.theWorld, pcx, pcz, viewDistance + 2) / 1048576.0,
                ccw instanceof ClientCubicWorld ? ((ClientCubicWorld) ccw).loadedCubeCount() : -1));
        if (ccw instanceof ClientCubicWorld) {
            report.benchLine(
                p + "cubic_client "
                    + ((ClientCubicWorld) ccw).stats()
                    + "; "
                    + CubicPackets.stats()
                    + "; rebuild: "
                    + CubeRebuild.stats());
        }
        // Сервер — в его потоке (списки колонок меняются в тике)
        serverTasks.add(() -> {
            WorldServer sw = MinecraftServer.getServer()
                .worldServerForDimension(0);
            Object sc = ((ICubicWorld) sw).eh$cubic();
            report.benchLine(
                String.format(
                    Locale.ROOT,
                    "%sdata_server server_mb=%.1f server_cubes=%d",
                    p,
                    dataBytes(sw, 0, 0, 0) / 1048576.0,
                    sc instanceof CubicWorld ? ((CubicWorld) sc).loadedCubeCount() : -1));
            // C6: спавн мобов за отрезок и мобы в мире
            int hostile = 0, passive = 0;
            for (Object o : sw.loadedEntityList) {
                if (o instanceof net.minecraft.entity.monster.IMob) {
                    hostile++;
                } else if (o instanceof net.minecraft.entity.EntityLiving) {
                    passive++;
                }
            }
            long passes = SpawnTiming.passes;
            report.benchLine(
                String.format(
                    Locale.ROOT,
                    "%sspawn passes=%d ms_mean=%.3f max_ms=%.2f over5ms=%d hostile=%d passive=%d entities=%d",
                    p,
                    passes,
                    passes == 0 ? 0 : SpawnTiming.nanos / 1e6 / passes,
                    SpawnTiming.maxNanos / 1e6,
                    SpawnTiming.over5,
                    hostile,
                    passive,
                    sw.loadedEntityList.size()));
            if (sc instanceof CubicWorld) {
                report.benchLine(p + "cubic_send " + ((CubicWorld) sc).players.stats());
                report.benchLine(p + "cubic_world " + ((CubicWorld) sc).stats());
            }
        });
        // Конвейер G6 и пул: накопительно с запуска
        report.benchLine(p + "pipeline " + DecoratePipeline.stats() + " pool_queue=" + TerrainPool.queueSize());
    }

    /** Стоимость генерации по профайлеру: на чанк и на секцию */
    private void genCost(String p, long[][] from, long[][] to, double seconds) {
        GenProfiler.Stage[] stages = GenProfiler.Stage.values();
        long chunks = to[GenProfiler.Stage.LOAD_GEN.ordinal()][1] - from[GenProfiler.Stage.LOAD_GEN.ordinal()][1];
        double load = 0, populate = 0, light = 0;
        StringBuilder sb = new StringBuilder(p + "stages");
        for (int i = 0; i < stages.length; i++) {
            double d = (to[i][0] - from[i][0]) / 1e6;
            long c = to[i][1] - from[i][1];
            String n = stages[i].name();
            if (n.equals("LOAD_GEN")) {
                load += d;
            } else if (n.startsWith("POPULATE_")) {
                populate += d;
            } else if (n.startsWith("LIGHT_") || n.equals("RELIGHT_COLUMN")) {
                light += d;
            }
            if (d >= 0.5) {
                sb.append(String.format(Locale.ROOT, " %s=%.0f/%d", n, d, c));
            }
        }
        double per = chunks > 0 ? 1.0 / chunks : 0;
        double total = load + populate + light;
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%sgen_cost chunks=%d chunks_per_s=%.1f ms_per_chunk=%.2f ms_per_section=%.4f load_gen=%.2f populate=%.2f light=%.2f",
                p,
                chunks,
                chunks / seconds,
                total * per,
                total * per / Math.max(1, sectionCount),
                load * per,
                populate * per,
                light * per));
        report.benchLine(sb.toString());
    }

    private List<double[]> ticksOf(int tag) {
        List<double[]> out = new ArrayList<>();
        for (double[] r : serverTicks) {
            if ((int) r[0] == tag) {
                out.add(r);
            }
        }
        return out;
    }

    private double[] framesOf(int tag) {
        List<Double> out = new ArrayList<>();
        for (double[] f : frames) {
            if ((int) f[0] == tag) {
                out.add(f[1]);
            }
        }
        double[] v = new double[out.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = out.get(i);
        }
        return v;
    }

    /** Сдвиг по y до точки, вокруг которой куб 9×9×9 из воздуха; 0 — не найдено */
    private static double airShift(World world, double x, double y, double z) {
        int bx = MathHelper.floor_double(x), by = MathHelper.floor_double(y), bz = MathHelper.floor_double(z);
        for (int d = 0; d < 300; d++) {
            for (int sign = 1; sign >= -1; sign -= 2) {
                int cy = by + d * sign;
                if (isAirCube(world, bx, cy, bz, 4)) {
                    return cy - by;
                }
            }
        }
        return 0;
    }

    private static boolean isAirCube(World world, int x, int y, int z, int r) {
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (world.getBlock(x + dx, y + dy, z + dz) != Blocks.air) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Дыры в кадре: видимые непустые секции без геометрии; ожидание по закону Литтла */
    private void holes(String p, int tag) {
        List<Double> counts = new ArrayList<>();
        double sum = 0, near = 0, time = 0, calls = 0;
        int withHoles = 0, nearCount = 0, near32 = 0;
        for (double[] f : frames) {
            if ((int) f[0] != tag) {
                continue;
            }
            counts.add(f[4]);
            sum += f[4] * f[1];
            time += f[1];
            calls += f[6];
            if (f[4] > 0) {
                withHoles++;
                near += f[5];
                nearCount++;
                if (f[5] < 32) {
                    near32++;
                }
            }
        }
        if (counts.isEmpty()) {
            return;
        }
        double[] v = new double[counts.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = counts.get(i);
        }
        Arrays.sort(v);
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%sholes mean=%.1f p50=%.0f p90=%.0f max=%.0f frames_with=%.1f%% near32_frames=%.1f%% nearest_mean=%.1f update_calls_per_frame=%.2f",
                p,
                sum / Math.max(1e-9, time),
                v[v.length / 2],
                v[(int) (v.length * 0.9)],
                v[v.length - 1],
                100.0 * withHoles / v.length,
                100.0 * near32 / v.length,
                nearCount > 0 ? near / nearCount : -1,
                calls / v.length));
    }

    /** Пересборки рендер-чанков: в секунду и наибольшее число за кадр */
    private void rebuilds(String p, int tag, double seconds) {
        int total = 0, max = 0;
        double ms = 0, maxMs = 0;
        for (double[] f : frames) {
            if ((int) f[0] == tag) {
                total += (int) f[2];
                max = Math.max(max, (int) f[2]);
                ms += f[3];
                maxMs = Math.max(maxMs, f[3]);
            }
        }
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%schunk_rebuilds total=%d per_s=%.0f max_per_frame=%d ms_per_s=%.1f max_ms_per_frame=%.1f",
                p,
                total,
                total / seconds,
                max,
                ms / seconds,
                maxMs));
    }

    private static double[] column(List<double[]> rows, int col) {
        double[] v = new double[rows.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = rows.get(i)[col];
        }
        return v;
    }

    private static double sq(double v) {
        return v * v;
    }

    /** p50, p90, p99, максимум и среднее, мс */
    private void stats(String name, double[] values) {
        if (values.length == 0) {
            report.benchLine(name + " n=0");
            return;
        }
        double[] v = values.clone();
        Arrays.sort(v);
        double sum = 0;
        for (double d : v) {
            sum += d;
        }
        report.benchLine(
            String.format(
                Locale.ROOT,
                "%s p50=%.2f p90=%.2f p99=%.2f max=%.2f mean=%.2f n=%d",
                name,
                v[v.length / 2],
                v[(int) (v.length * 0.9)],
                v[Math.min(v.length - 1, (int) (v.length * 0.99))],
                v[v.length - 1],
                sum / v.length,
                v.length));
    }

    private void overs(String name, double[] ms) {
        int over50 = 0, over100 = 0;
        for (double v : ms) {
            over50 += v > 50 ? 1 : 0;
            over100 += v > 100 ? 1 : 0;
        }
        report.benchLine(String.format(Locale.ROOT, "%s over50=%d over100=%d of=%d", name, over50, over100, ms.length));
    }

    private void writeFiles() {
        try (PrintWriter out = new PrintWriter(new File("flight-ticks.txt"), "UTF-8")) {
            out.println("# segment phase tick_ms x y z chunk_loads");
            for (double[] r : serverTicks) {
                out.printf(
                    Locale.ROOT,
                    "%s %s %.3f %.2f %.2f %.2f %d%n",
                    segmentName((int) r[0]),
                    (int) r[0] % 2 == 1 ? "move" : "warm",
                    r[1],
                    r[2],
                    r[3],
                    r[4],
                    (int) r[5]);
            }
        } catch (IOException e) {
            report.info("flight: cannot write flight-ticks.txt: " + e);
        }
        try (PrintWriter out = new PrintWriter(new File("flight-frames.txt"), "UTF-8")) {
            out.println("# segment phase frame_ms rebuilds rebuild_ms");
            for (double[] f : frames) {
                out.printf(
                    Locale.ROOT,
                    "%s %s %.3f %d %.3f%n",
                    segmentName((int) f[0]),
                    (int) f[0] % 2 == 1 ? "move" : "warm",
                    f[1],
                    (int) f[2],
                    f[3]);
            }
        } catch (IOException e) {
            report.info("flight: cannot write flight-frames.txt: " + e);
        }
    }

    private void finish(Minecraft mc) {
        done = true;
        state = State.DONE;
        phaseTag = -1;
        if (!totalsTicks.isEmpty()) {
            double[] ms = column(totalsTicks, 1);
            stats("flight total server_tick", ms);
            overs("flight total server_ticks_over", ms);
            List<Double> all = new ArrayList<>();
            for (double[] f : frames) {
                if ((int) f[0] % 2 == 1) {
                    all.add(f[1]);
                }
            }
            double[] fr = new double[all.size()];
            for (int i = 0; i < fr.length; i++) {
                fr[i] = all.get(i);
            }
            stats("flight total client_frame", fr);
        }
        // Строки сервера последнего отрезка пишет поток сервера: ждём их не дольше 3 с
        long until = System.nanoTime() + 3_000_000_000L;
        while (!serverTasks.isEmpty() && System.nanoTime() < until) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                break;
            }
        }
        report.benchLine("flight total long_ticks_over100 " + longTickCount.get());
        for (String l : longTicks) {
            report.info("flight long " + l);
        }
        writeFiles();
        FMLCommonHandler.instance()
            .bus()
            .unregister(this);
        MinecraftForge.EVENT_BUS.unregister(this);
        if (mc.theWorld != null) {
            mc.theWorld.sendQuittingDisconnectingPacket();
            mc.loadWorld(null);
            mc.displayGuiScreen(new GuiMainMenu());
        }
        report.writeReport();
        mc.shutdown();
    }
}

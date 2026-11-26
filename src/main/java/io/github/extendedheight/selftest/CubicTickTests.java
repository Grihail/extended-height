package io.github.extendedheight.selftest;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.TreeSet;
import java.util.UUID;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.entity.monster.EntityWitch;
import net.minecraft.entity.monster.IMob;
import net.minecraft.entity.passive.EntityPig;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.world.ChunkCache;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.ForgeChunkManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;

import com.mojang.authlib.GameProfile;

import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.VoidEffects;
import io.github.extendedheight.api.gen.CubeEvent;
import io.github.extendedheight.api.gen.CubicWorlds;
import io.github.extendedheight.api.gen.DimensionProviders;
import io.github.extendedheight.api.gen.HeightSpawns;
import io.github.extendedheight.api.gen.HeightWeather;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.VoidEffectsResolver;
import io.github.extendedheight.core.cubic.Cube;
import io.github.extendedheight.core.cubic.CubicColumn;
import io.github.extendedheight.core.cubic.CubicHooks;
import io.github.extendedheight.core.cubic.CubicTickets;
import io.github.extendedheight.core.cubic.CubicWorld;
import io.github.extendedheight.mixins.early.cubic.WorldServerTicksAccessor;
import io.github.extendedheight.selftest.bench2048.RootsCubicGenerator;

/** Фаза cubic-world (C6): тики, вода и песок в шахту, часы у края, спавн, тикеты, сущности, ChunkCache */
final class CubicTickTests {

    static final int DIM = CubicWorldTests.DIM;
    /** Горизонтальная и вертикальная дальность коробки игрока в фазе */
    private static final int H = 4;
    /** Место опытов: далеко от начала координат, над «корнями» (там всё сгенерировано пустым) */
    private static final int X0 = 200_000, Z0 = 200_000, Y0 = 3000;

    private final SelfTest t;
    private final MinecraftServer server;
    private WorldServer w;
    private CubicWorld cw;
    private FakePlayer player;

    CubicTickTests(SelfTest t, MinecraftServer server) {
        this.t = t;
        this.server = server;
    }

    static void preInit() {
        CubicWorldTests.preInit();
    }

    void run() throws Exception {
        w = server.worldServerForDimension(DIM);
        cw = (CubicWorld) ((ICubicWorld) w).eh$cubic();
        t.check("dim " + DIM + " is cubic", cw != null, w);
        if (cw == null) {
            return;
        }
        cw.benchH = H;
        try {
            spawnPoint();
            player.setPosition(X0 + 8.5, Y0, Z0 + 8.5);
            w.playerEntities.add(player);
            settle(400);
            api11();
            tickIndex();
            sandShaft();
            waterShaft();
            clock();
            randomTicksAndWeather();
            heightWeather();
            entities();
            chunkCache();
            mobSpawn();
            heightSpawnRules();
            tickets();
            hintCheck();
            windowContract();
            yLimit();
        } finally {
            if (player != null) {
                w.playerEntities.remove(player);
            }
            cw.benchH = 0;
            t.info("cubic-world: world " + cw.stats());
        }
    }

    // ---- помощники ----

    /** Тик мира без сети: время, кубы, запланированные тики, случайные тики, сущности */
    private void tick(boolean blocks, boolean entities) {
        // Время измерения 4264 — время верхнего мира (DerivedWorldInfo свои часы не пишет)
        server.worldServerForDimension(0)
            .getWorldInfo()
            .incrementTotalWorldTime(w.getTotalWorldTime() + 1);
        CubicHooks.tick(cw);
        w.tickUpdates(false);
        if (blocks) {
            CubicHooks.tickBlocks(cw);
        }
        if (entities) {
            w.updateEntities();
        }
    }

    /** Коробка вокруг игрока загрузилась (не дольше limit тиков) */
    private int settle(int limit) {
        int pcx = MathHelper.floor_double(player.posX) >> 4, pcy = MathHelper.floor_double(player.posY) >> 4,
            pcz = MathHelper.floor_double(player.posZ) >> 4;
        for (int i = 0; i < limit; i++) {
            tick(false, false);
            if (boxLoaded(pcx, pcy, pcz)) {
                return i;
            }
            sleep(2);
        }
        return -1;
    }

    private boolean boxLoaded(int pcx, int pcy, int pcz) {
        for (int x = -H; x <= H; x++) {
            for (int z = -H; z <= H; z++) {
                for (int y = -H; y <= H; y++) {
                    if (!CubicWorlds.isCubeLoaded(w, pcx + x, pcy + y, pcz + z)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static void sleep(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread()
                .interrupt();
        }
    }

    private void move(double x, double y, double z) {
        player.setPosition(x, y, z);
        player.lastTickPosX = player.prevPosX = x;
        player.lastTickPosY = player.prevPosY = y;
        player.lastTickPosZ = player.prevPosZ = z;
        int n = settle(600);
        // Выгрузка дальнего — раз в 20 тиков
        for (int i = 0; i < 40; i++) {
            tick(false, false);
        }
        t.info(String.format(Locale.ROOT, "cubic-world: player at %.0f %.0f %.0f, box loaded in %d ticks", x, y, z, n));
    }

    /** Низ загруженного под точкой: y нижнего блока самого нижнего загруженного куба подряд */
    private int loadedBottom(int x, int y, int z) {
        int cy = y >> 4;
        while (CubicWorlds.isCubeLoaded(w, x >> 4, cy - 1, z >> 4)) {
            cy--;
        }
        return cy << 4;
    }

    /** Верх загруженного над точкой: y верхнего блока самого верхнего загруженного куба подряд */
    private int loadedTop(int x, int y, int z) {
        int cy = y >> 4;
        while (CubicWorlds.isCubeLoaded(w, x >> 4, cy + 1, z >> 4)) {
            cy++;
        }
        return (cy << 4) + 15;
    }

    /** Труба из камня 3×3 со стенками, внутри воздух */
    private void tube(int x, int z, int yLo, int yHi) {
        for (int y = yLo; y <= yHi; y++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    w.setBlock(x + dx, y, z + dz, dx == 0 && dz == 0 ? Blocks.air : Blocks.stone, 0, 2);
                }
            }
        }
    }

    /** Сила дождя измерения (ваниль копит её в тике погоды) */
    private void rain(float strength) {
        w.rainingStrength = strength;
        w.prevRainingStrength = strength;
    }

    // ---- сценарии ----

    /** Точка появления игрока: над сгенерированной землёй, не в воздухе и не в камне */
    private void spawnPoint() {
        long gen0 = cw.spawnPointGenerates;
        long t0 = System.nanoTime();
        player = FakePlayerFactory
            .get(w, new GameProfile(UUID.fromString("e4a7c6c6-0000-4000-8000-00000000c6c6"), "[eh-c6]"));
        double ms = (System.nanoTime() - t0) / 1e6;
        int x = MathHelper.floor_double(player.posX), y = MathHelper.floor_double(player.posY),
            z = MathHelper.floor_double(player.posZ);
        Block below = CubicWorlds.peekBlock(w, x, y - 1, z), at = CubicWorlds.peekBlock(w, x, y, z),
            above = CubicWorlds.peekBlock(w, x, y + 1, z);
        boolean belowGen = CubicWorlds.isCubeLoaded(w, x >> 4, (y - 1) >> 4, z >> 4);
        t.check(
            "player spawn point stands on generated ground (not in the air, not inside stone)",
            belowGen && below.getLightOpacity() > 0 && at.getLightOpacity() == 0 && above.getLightOpacity() == 0,
            String.format(
                Locale.ROOT,
                "at %d %d %d: below %s (cube loaded %s), at %s, above %s; %d cubes generated for it, %.0f ms",
                x,
                y,
                z,
                below.getUnlocalizedName(),
                belowGen,
                at.getUnlocalizedName(),
                above.getUnlocalizedName(),
                cw.spawnPointGenerates - gen0,
                ms));
        t.info(
            String.format(
                Locale.ROOT,
                "cubic-world: spawn point %d %d %d, top by index %d, %d cubes generated, %.0f ms",
                x,
                y,
                z,
                CubicWorlds.surfaceTop(w, x, z),
                cw.spawnPointGenerates - gen0,
                ms));
    }

    /** Ловит CubeEvent.Load одного куба: число событий и признак isNew последнего */
    public static final class LoadProbe {

        private final WorldServer world;
        private final int cx, cy, cz;
        int events;
        boolean lastNew;

        LoadProbe(WorldServer world, int cx, int cy, int cz) {
            this.world = world;
            this.cx = cx;
            this.cy = cy;
            this.cz = cz;
        }

        @SubscribeEvent
        public void onLoad(CubeEvent.Load e) {
            if (e.world == world && e.cx == cx && e.cy == cy && e.cz == cz) {
                events++;
                lastNew = e.isNew;
            }
        }
    }

    /** API 1.1: isNew у CubeEvent.Load, режим и пределы мира, биом и пустота по id измерения */
    private void api11() {
        // Новый куб вдали от опытов: генерация — isNew, выгрузка и загрузка с диска — нет
        int cx = (X0 >> 4) - 30, cy = (Y0 >> 4) + 3, cz = (Z0 >> 4) - 30;
        LoadProbe probe = new LoadProbe(w, cx, cy, cz);
        MinecraftForge.EVENT_BUS.register(probe);
        int genEvents, diskEvents;
        boolean genNew, diskNew, wasLoaded, unloaded, loaded;
        try {
            wasLoaded = CubicWorlds.isCubeLoaded(w, cx, cy, cz);
            Cube c = cw.provideCube(cx, cy, cz);
            genEvents = probe.events;
            genNew = probe.lastNew;
            unloaded = c != null && cw.unloadCube(cw.peekColumn(cx, cz), c, false);
            loaded = cw.loadCube(cx, cy, cz) != null;
            diskEvents = probe.events - genEvents;
            diskNew = probe.lastNew;
        } finally {
            MinecraftForge.EVENT_BUS.unregister(probe);
        }
        t.check(
            "API 1.1: CubeEvent.Load.isNew is true after generation and false after a load from disk",
            !wasLoaded && genEvents == 1 && genNew && unloaded && loaded && diskEvents == 1 && !diskNew,
            "was loaded " + wasLoaded
                + ", generated: events "
                + genEvents
                + " isNew "
                + genNew
                + "; unloaded "
                + unloaded
                + ", from disk: loaded "
                + loaded
                + " events "
                + diskEvents
                + " isNew "
                + diskNew);
        // Режим и настоящие пределы: кубический — предел мира, верхний мир — его диапазон
        WorldServer ow = server.worldServerForDimension(0);
        CubicWorlds.Mode om = CubicWorlds.mode(ow);
        boolean limits = CubicWorlds.mode(w) == CubicWorlds.Mode.CUBIC && CubicWorlds.minY(w) == cw.minCubeY << 4
            && CubicWorlds.maxY(w) == (cw.maxCubeYExcl << 4) - 1
            && CubicWorlds.minY(w) == -(1 << 25)
            && CubicWorlds.maxY(w) == (1 << 25) - 1
            && ExtendedHeight.getMinY(w) == 0
            && ExtendedHeight.getMaxY(w) == 255
            && om == (ExtendedHeight.isExtended(ow) ? CubicWorlds.Mode.FIXED : CubicWorlds.Mode.VANILLA)
            && CubicWorlds.minY(ow) == ExtendedHeight.getMinY(ow)
            && CubicWorlds.maxY(ow) == ExtendedHeight.getMaxY(ow);
        t.check(
            "API 1.1: CubicWorlds.mode, minY, maxY (cubic: the world limit, not the 0..255 window)",
            limits,
            "dim " + DIM
                + " "
                + CubicWorlds.mode(w)
                + " "
                + CubicWorlds.minY(w)
                + ".."
                + CubicWorlds.maxY(w)
                + ", dim 0 "
                + om
                + " "
                + CubicWorlds.minY(ow)
                + ".."
                + CubicWorlds.maxY(ow));
        // Биом и пустота по id измерения: важнее WorldProvider, после снятия — как было
        int bx = X0 + 8, by = Y0, bz = Z0 + 8;
        BiomeGenBase before = ExtendedHeight.getBiome(w, bx, by, bz);
        VoidEffects mine = VoidEffects.of(true, -77, 0.25F);
        BiomeGenBase reg;
        VoidEffects regV;
        DimensionProviders.registerBiomeAt(DIM, (world, x, y, z, column) -> BiomeGenBase.desert);
        DimensionProviders.registerVoidEffects(DIM, world -> mine);
        try {
            reg = ExtendedHeight.getBiome(w, bx, by, bz);
            regV = VoidEffectsResolver.worldChoice(w);
        } finally {
            DimensionProviders.unregisterBiomeAt(DIM);
            DimensionProviders.unregisterVoidEffects(DIM);
        }
        BiomeGenBase after = ExtendedHeight.getBiome(w, bx, by, bz);
        VoidEffects afterV = VoidEffectsResolver.worldChoice(w);
        t.check(
            "API 1.1: biome-at and void effects registered by dimension id win over the WorldProvider; removable",
            reg == BiomeGenBase.desert && regV == mine && after == before && afterV != mine,
            "registered " + reg.biomeName
                + " / void "
                + (regV == mine)
                + ", before "
                + before.biomeName
                + ", after "
                + after.biomeName
                + " / void "
                + (afterV == mine));
    }

    /** Индекс тиков по кубам: совпадает с перебором очереди; выгрузка и загрузка куба переносят его тики */
    private void tickIndex() {
        WorldServerTicksAccessor acc = (WorldServerTicksAccessor) w;
        Random r = new Random(6);
        int n = 20000;
        for (int i = 0; i < n; i++) {
            int x = X0 + r.nextInt(16 * 7) - 48, y = Y0 + r.nextInt(16 * 7) - 48, z = Z0 + r.nextInt(16 * 7) - 48;
            w.scheduleBlockUpdate(x, y, z, Blocks.stone, 100_000 + r.nextInt(1000));
        }
        TreeSet tree = acc.eh$tickTree();
        int inTree = tree.size();
        // Перебор очереди против индекса на кубе (cx, cy, cz) игрока
        int pcx = (X0 >> 4) + 1, pcy = Y0 >> 4, pcz = Z0 >> 4;
        Cube cube = cw.peekCube(pcx, pcy, pcz);
        int brute = 0;
        long b0 = System.nanoTime();
        for (Object o : tree) {
            NextTickListEntry e = (NextTickListEntry) o;
            if (e.xCoord >> 4 == pcx && e.yCoord >> 4 == pcy && e.zCoord >> 4 == pcz) {
                brute++;
            }
        }
        double bruteMs = (System.nanoTime() - b0) / 1e6;
        long x0 = System.nanoTime();
        int byIndex = cw.benchCubeTicks(pcx, pcy, pcz);
        double indexTakeMs = (System.nanoTime() - x0) / 1e6;
        CubicColumn col = cw.peekColumn(pcx, pcz);
        long i0 = System.nanoTime();
        boolean unloaded = cube != null && cw.unloadCube(col, cube, false);
        double indexMs = (System.nanoTime() - i0) / 1e6;
        int after = tree.size();
        int left = 0;
        for (Object o : tree) {
            NextTickListEntry e = (NextTickListEntry) o;
            if (e.xCoord >> 4 == pcx && e.yCoord >> 4 == pcy && e.zCoord >> 4 == pcz) {
                left++;
            }
        }
        boolean loaded = cw.loadCube(pcx, pcy, pcz) != null;
        int back = tree.size();
        t.check(
            "tick index: unloading a cube takes exactly its scheduled ticks off the world, loading puts them back",
            unloaded && brute > 0
                && byIndex == brute
                && inTree - after == brute
                && left == 0
                && loaded
                && back == inTree,
            String.format(
                Locale.ROOT,
                "%d ticks in world, %d in the cube by scan; after unload %d (left in cube %d), after load %d",
                inTree,
                brute,
                after,
                left,
                back));
        t.info(
            String.format(
                Locale.ROOT,
                "cubic-world: ticks of one cube with %d ticks in the world: index %.3f ms, scan of the whole queue %.3f ms; whole unload %.2f ms",
                inTree,
                indexTakeMs,
                bruteMs,
                indexMs));
        // Убрать опытные тики
        Iterator it = tree.iterator();
        while (it.hasNext()) {
            NextTickListEntry e = (NextTickListEntry) it.next();
            if (e.func_151351_a() == Blocks.stone) {
                acc.eh$tickSet()
                    .remove(e);
                it.remove();
                CubicHooks.tickRemoved(cw, e);
            }
        }
    }

    /** Вода в шахту: течёт до края загруженного и ждёт, кубы ниже не тянет; ниже — после загрузки */
    private void waterShaft() {
        int x = X0 + 4, z = Z0 + 4;
        int bottom = loadedBottom(x, Y0, z), top = bottom + 120;
        tube(x, z, bottom, top);
        long loads0 = cw.syncLoads, ung0 = cw.readUngenerated, wait0 = cw.updates.ticksWaited;
        w.setBlock(x, top, z, Blocks.flowing_water, 0, 3);
        int lowest = Integer.MAX_VALUE;
        for (int i = 0; i < 1000; i++) {
            tick(false, false);
        }
        for (int y = top; y >= bottom - 32; y--) {
            Block b = CubicWorlds.peekBlock(w, x, y, z);
            if (b == Blocks.water || b == Blocks.flowing_water) {
                lowest = y;
            }
        }
        t.check(
            "water in a shaft flows to the edge of the loaded area and waits there (no cube loads)",
            lowest <= bottom + 2 && lowest >= bottom
                && cw.syncLoads == loads0
                && cw.readUngenerated == ung0
                && cw.updates.ticksWaited > wait0,
            String.format(
                Locale.ROOT,
                "lowest water %d (edge %d), syncLoads +%d, readUngenerated +%d, waited +%d",
                lowest,
                bottom,
                cw.syncLoads - loads0,
                cw.readUngenerated - ung0,
                cw.updates.ticksWaited - wait0));
        // Игрок ниже: кубы под шахтой загружены — вода течёт дальше
        move(X0 + 8.5, Y0 - 48, Z0 + 8.5);
        for (int i = 0; i < 200; i++) {
            tick(false, false);
        }
        int below = 0;
        for (int y = bottom - 1; y >= bottom - 20; y--) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    Block b = CubicWorlds.peekBlock(w, x + dx, y, z + dz);
                    if (b == Blocks.water || b == Blocks.flowing_water) {
                        below++;
                    }
                }
            }
        }
        t.check("water continues below once the cubes there are loaded", below > 0, below + " water blocks below");
        move(X0 + 8.5, Y0, Z0 + 8.5);
    }

    /** Песок в шахту: у края загруженного падает мгновенно до края; в середине коробки — сущностью до пола */
    private void sandShaft() {
        int x = X0 + 4, z = Z0 + 12;
        int bottom = loadedBottom(x, Y0, z), top = bottom + 120;
        tube(x, z, bottom, top);
        long loads0 = cw.syncLoads, ung0 = cw.readUngenerated;
        // Пол на середине; песок сверху (кубы ±32 не все загружены) — мгновенно на пол, под полом — до края
        int floor = bottom + 40;
        w.setBlock(x, floor, z, Blocks.stone, 0, 2);
        w.setBlock(x, top, z, Blocks.sand, 0, 3);
        w.setBlock(x, bottom + 20, z, Blocks.sand, 0, 3);
        // Вторая шахта: всё вокруг загружено — падает сущность
        int ex = X0 + 10, ez = Z0 + 4, efloor = (Y0 >> 4 << 4) - 6;
        tube(ex, ez, efloor, efloor + 40);
        w.setBlock(ex, efloor, ez, Blocks.stone, 0, 2);
        w.setBlock(ex, efloor + 30, ez, Blocks.sand, 0, 3);
        for (int i = 0; i < 200; i++) {
            tick(false, true);
        }
        Block onFloor = CubicWorlds.peekBlock(w, x, floor + 1, z), atTop = CubicWorlds.peekBlock(w, x, top, z);
        Block edge = CubicWorlds.peekBlock(w, x, bottom, z),
            entityLanded = CubicWorlds.peekBlock(w, ex, efloor + 1, ez);
        t.check(
            "sand in a shaft: falls onto the floor; under it stops at the edge of the loaded area; mid-box falls as an entity",
            onFloor == Blocks.sand && atTop == Blocks.air
                && edge == Blocks.sand
                && entityLanded == Blocks.sand
                && cw.syncLoads == loads0
                && cw.readUngenerated == ung0,
            String.format(
                Locale.ROOT,
                "on floor %s, top %s, at the edge %s, entity landed %s, syncLoads +%d, readUngenerated +%d",
                onFloor.getUnlocalizedName(),
                atTop.getUnlocalizedName(),
                edge.getUnlocalizedName(),
                entityLanded.getUnlocalizedName(),
                cw.syncLoads - loads0,
                cw.readUngenerated - ung0));
    }

    /** Часы из повторителей: 4 повторителя и 4 провода по кругу 3×3 */
    private void buildClock(int x, int y, int z) {
        int[][] ring = { { 0, 0, -1 }, { 1, 0, 1 }, { 2, 0, -1 }, { 2, 1, 2 }, { 2, 2, -1 }, { 1, 2, 3 }, { 0, 2, -1 },
            { 0, 1, 0 } };
        for (int[] c : ring) {
            w.setBlock(x + c[0], y - 1, z + c[1], Blocks.stone, 0, 2);
        }
        for (int[] c : ring) {
            if (c[2] < 0) {
                w.setBlock(x + c[0], y, z + c[1], Blocks.redstone_wire, 0, 3);
            } else {
                w.setBlock(x + c[0], y, z + c[1], Blocks.unpowered_repeater, c[2], 3);
            }
        }
        // Толчок: один повторитель включён и ждёт тика
        w.setBlock(x + 1, y, z, Blocks.powered_repeater, 1, 3);
        w.scheduleBlockUpdate(x + 1, y, z, Blocks.powered_repeater, 2);
    }

    /** Переключения повторителей часов за n тиков */
    private int clockToggles(int x, int y, int z, int n) {
        int toggles = 0;
        Block last = CubicWorlds.peekBlock(w, x + 1, y, z);
        for (int i = 0; i < n; i++) {
            tick(false, false);
            Block b = CubicWorlds.peekBlock(w, x + 1, y, z);
            if (b != last) {
                toggles++;
                last = b;
            }
        }
        return toggles;
    }

    /** Редстоун-часы на y = 3000: тикают; у края ждут; выгрузка и загрузка куба уносят и возвращают их тики */
    private void clock() {
        int x = X0 + 10, y = Y0 + 2, z = Z0 + 10;
        buildClock(x, y, z);
        long ung0 = cw.readUngenerated, loads0 = cw.syncLoads;
        int toggles = clockToggles(x, y, z, 200);
        t.check(
            "redstone clock at y = 3000 ticks",
            toggles >= 4 && cw.readUngenerated == ung0 && cw.syncLoads == loads0,
            toggles + " toggles in 200 ticks");
        // Игрок далеко: куб часов выгружается вместе с их тиками
        move(X0 + 8.5 + 16 * (2 * H + 4), Y0, Z0 + 8.5);
        boolean gone = !CubicWorlds.isCubeLoaded(w, x >> 4, y >> 4, z >> 4);
        int ticksHere = 0;
        for (Object o : ((WorldServerTicksAccessor) w).eh$tickTree()) {
            NextTickListEntry e = (NextTickListEntry) o;
            if (e.xCoord >> 4 == x >> 4 && e.yCoord >> 4 == y >> 4 && e.zCoord >> 4 == z >> 4) {
                ticksHere++;
            }
        }
        move(X0 + 8.5, Y0, Z0 + 8.5);
        int again = clockToggles(x, y, z, 200);
        t.check(
            "clock cube unloads with its ticks and keeps ticking after load",
            gone && ticksHere == 0 && again >= 4,
            "unloaded " + gone + ", ticks left in world " + ticksHere + ", toggles after load " + again);
        // Часы у самого края коробки: соседний куб не загружен — тики ждут, кубы не тянутся
        int ex = X0 + 2, ez = Z0 + 2;
        int top = loadedTop(ex, Y0, ez);
        buildClock(ex, top, ez);
        // Провод при установке читает блок над собой и мог поднять куб сверху с диска: он снова уходит
        Cube above = cw.peekCube(ex >> 4, (top >> 4) + 1, ez >> 4);
        if (above != null) {
            cw.unloadCube(cw.peekColumn(ex >> 4, ez >> 4), above, true);
        }
        long wait0 = cw.updates.ticksWaited;
        long ung1 = cw.readUngenerated, loads1 = cw.syncLoads;
        int edge = clockToggles(ex, top, ez, 200);
        t.check(
            "clock at the top edge of the loaded area waits for the cube above (no cube loads)",
            cw.updates.ticksWaited > wait0 && cw.readUngenerated == ung1 && cw.syncLoads == loads1,
            "toggles " + edge + ", waited +" + (cw.updates.ticksWaited - wait0));
    }

    /** Случайные тики и погода по кубам: дёшево, снег на открытых местах, без подгрузки */
    private void randomTicksAndWeather() {
        rain(1.0F);
        long miss0 = cw.noLoadMisses, cubes0 = cw.updates.cubesTicked, weather0 = cw.updates.columnsWeather;
        long ns0 = cw.updates.nanos, loads0 = cw.syncLoads;
        int n = 1200;
        for (int i = 0; i < n; i++) {
            tick(true, false);
        }
        int snow = 0;
        for (int dx = -40; dx <= 40; dx++) {
            for (int dz = -40; dz <= 40; dz++) {
                for (int y = Y0 - 60; y <= Y0 + 75; y++) {
                    if (CubicWorlds.peekBlock(w, X0 + dx, y, Z0 + dz) == Blocks.snow_layer) {
                        snow++;
                    }
                }
            }
        }
        rain(0.0F);
        double ms = (cw.updates.nanos - ns0) / 1e6 / n;
        t.check(
            "random ticks and weather by cubes: snow on open tops, no cube loads, few no-load misses",
            snow > 0 && cw.syncLoads == loads0 && (cw.noLoadMisses - miss0) / (double) n < 50,
            String.format(
                Locale.ROOT,
                "snow %d, cubes ticked %.0f per tick, weather columns %d, no-load misses %.1f per tick, %.3f ms per tick",
                snow,
                (cw.updates.cubesTicked - cubes0) / (double) n,
                cw.updates.columnsWeather - weather0,
                (cw.noLoadMisses - miss0) / (double) n,
                ms));
    }

    /** Сущности: в несгенерированном кубе ждут без генерации; спавн туда — отказ; AABB огромной высоты дешёв */
    private void entities() {
        long sync0 = cw.syncGenerates, defer0 = cw.entityDefers, refused0 = cw.spawnRefused;
        EntityPig forced = new EntityPig(w);
        forced.setLocationAndAngles(X0 + 0.5, -20_000, Z0 + 0.5, 0, 0);
        forced.forceSpawn = true;
        boolean forcedIn = w.spawnEntityInWorld(forced);
        EntityPig normal = new EntityPig(w);
        normal.setLocationAndAngles(X0 + 0.5, -20_000, Z0 + 0.5, 0, 0);
        boolean normalIn = w.spawnEntityInWorld(normal);
        for (int i = 0; i < 5; i++) {
            tick(false, true);
        }
        t.check(
            "entity in an ungenerated cube waits without generation; a normal spawn there is refused",
            forcedIn && !forced.addedToChunk
                && !normalIn
                && cw.syncGenerates == sync0
                && cw.entityDefers > defer0
                && cw.spawnRefused > refused0
                && !CubicWorlds.isCubeLoaded(w, X0 >> 4, -20_000 >> 4, Z0 >> 4),
            String.format(
                Locale.ROOT,
                "forced %s (in cube %s), normal %s, syncGenerates +%d, defers +%d, refused +%d",
                forcedIn,
                forced.addedToChunk,
                normalIn,
                cw.syncGenerates - sync0,
                cw.entityDefers - defer0,
                cw.spawnRefused - refused0));
        forced.setDead();
        tick(false, true);
        // Свинья у игрока и запрос на ±10 млн блоков по высоте
        EntityPig pig = new EntityPig(w);
        pig.setLocationAndAngles(X0 + 8.5, Y0 + 1, Z0 + 8.5, 0, 0);
        boolean in = w.spawnEntityInWorld(pig);
        long t0 = System.nanoTime();
        List found = null;
        for (int i = 0; i < 100; i++) {
            found = w.getEntitiesWithinAABB(
                EntityPig.class,
                AxisAlignedBB.getBoundingBox(X0, -10_000_000, Z0, X0 + 16, 10_000_000, Z0 + 16));
        }
        double ms = (System.nanoTime() - t0) / 1e6 / 100;
        t.check(
            "AABB query 20 million blocks tall finds the entity and does not walk the whole height",
            in && found != null && found.contains(pig) && ms < 1.0,
            String.format(Locale.ROOT, "found %d, %.3f ms per query", found == null ? -1 : found.size(), ms));
        pig.setDead();
        tick(false, true);
    }

    /** ChunkCache сервера: весь Y, загруженные кубы как есть, незагруженные — непроходимы, без подгрузки */
    private void chunkCache() {
        long loads0 = cw.syncLoads, ung0 = cw.readUngenerated;
        int x = X0 + 4, z = Z0 + 4;
        ChunkCache cache = new ChunkCache(w, x - 8, Y0 - 200, z - 8, x + 8, Y0 + 200, z + 8, 1);
        Block inside = cache.getBlock(x - 1, Y0 + 10, z);
        Block far = cache.getBlock(x, Y0 - 150, z);
        Block real = CubicWorlds.peekBlock(w, x - 1, Y0 + 10, z);
        t.check(
            "server ChunkCache sees cubes outside 0..255; unloaded cubes are solid for path finding; no loads",
            inside == real && real == Blocks.stone
                && far == Blocks.bedrock
                && cw.syncLoads == loads0
                && cw.readUngenerated == ung0,
            "loaded " + inside.getUnlocalizedName()
                + " (real "
                + real.getUnlocalizedName()
                + "), unloaded "
                + far.getUnlocalizedName());
    }

    /** Спавн мобов в пещерах «корней» около игрока: только в загруженных кубах около него по высоте, дёшево */
    private void mobSpawn() {
        double px = X0 + 8.5, py = -600, pz = Z0 + 8.5;
        w.difficultySetting = net.minecraft.world.EnumDifficulty.NORMAL;
        RootsCubicGenerator.spawnMobs = true;
        move(px, py, pz);
        int pcy = MathHelper.floor_double(py) >> 4;
        long spawned0 = cw.spawner.spawned, ns0 = cw.spawner.nanos, passes0 = cw.spawner.passes;
        long loads0 = cw.syncLoads, ung0 = cw.readUngenerated;
        cw.spawner.maxNanos = 0;
        int n = 600;
        for (int i = 0; i < n; i++) {
            tick(false, true);
            CubicHooks.spawnMobs(cw, true, true, i % 400 == 0);
        }
        int mobs = 0, outside = 0, maxDy = 0;
        for (Object o : w.loadedEntityList) {
            if (!(o instanceof EntityLiving) || o instanceof FakePlayer) {
                continue;
            }
            Entity e = (Entity) o;
            if (Math.abs(e.posX - px) > 16 * 9 || Math.abs(e.posZ - pz) > 16 * 9) {
                continue;
            }
            mobs++;
            int dy = Math.abs((MathHelper.floor_double(e.posY) >> 4) - pcy);
            maxDy = Math.max(maxDy, dy);
            if (dy > H || !CubicWorlds.isCubeLoaded(
                w,
                MathHelper.floor_double(e.posX) >> 4,
                MathHelper.floor_double(e.posY) >> 4,
                MathHelper.floor_double(e.posZ) >> 4)) {
                outside++;
            }
        }
        long passes = cw.spawner.passes - passes0;
        double mean = (cw.spawner.nanos - ns0) / 1e6 / Math.max(1, passes);
        double max = cw.spawner.maxNanos / 1e6;
        t.check(
            "mobs spawn only in loaded cubes near the player by height, cheaply, without cube loads",
            cw.spawner.spawned > spawned0 && outside == 0 && max < 25 && cw.syncLoads == loads0,
            String.format(
                Locale.ROOT,
                "spawned %d, mobs near %d (outside %d, max dy %d cubes), %.3f ms per pass (max %.2f), cap %d of %d cubes, readUngenerated +%d",
                cw.spawner.spawned - spawned0,
                mobs,
                outside,
                maxDy,
                mean,
                max,
                cw.spawner.lastCap,
                cw.spawner.lastCubes,
                cw.readUngenerated - ung0));
        int hostile = 0;
        for (Object o : w.loadedEntityList) {
            if (o instanceof IMob) {
                hostile++;
                ((Entity) o).setDead();
            }
        }
        tick(false, true);
        RootsCubicGenerator.spawnMobs = false;
        t.info("cubic-world: spawn " + cw.spawner.stats() + "; hostile in world " + hostile);
        move(X0 + 8.5, Y0, Z0 + 8.5);
    }

    /** Погода по высоте: провайдер «снег выше Y0 − 15» — снег на верхней площадке, на нижней ничего */
    private void heightWeather() {
        int ax = ((X0 >> 4) + 3) << 4, az = ((Z0 >> 4) - 3) << 4, bx = ax + 16;
        int yA = Y0, yB = Y0 - 30;
        int top = loadedTop(ax, Y0, az);
        platform(ax, az, yA, top);
        platform(bx, az, yB, top);
        HeightWeather.register(
            DIM,
            (world, x, y, z, biome) -> y > Y0 - 15 ? HeightWeather.Precipitation.SNOW
                : HeightWeather.Precipitation.NONE);
        try {
            int precA = w.getPrecipitationHeight(ax + 5, az + 5), precB = w.getPrecipitationHeight(bx + 5, az + 5);
            HeightWeather.Precipitation kA = HeightWeather.at(w, ax + 5, precA, az + 5);
            HeightWeather.Precipitation kB = HeightWeather.at(w, bx + 5, precB, az + 5);
            rain(1.0F);
            for (int i = 0; i < 800; i++) {
                tick(true, false);
            }
            rain(0.0F);
            int snowA = 0, snowB = 0;
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    snowA += CubicWorlds.peekBlock(w, ax + dx, yA + 1, az + dz) == Blocks.snow_layer ? 1 : 0;
                    snowB += CubicWorlds.peekBlock(w, bx + dx, yB + 1, az + dz) == Blocks.snow_layer ? 1 : 0;
                }
            }
            t.check(
                "height weather: precipitation height and kind by provider, snow only above the line",
                precA == yA + 1 && precB == yB + 1
                    && kA == HeightWeather.Precipitation.SNOW
                    && kB == HeightWeather.Precipitation.NONE
                    && snowA > 0
                    && snowB == 0,
                "upper top " + precA
                    + " "
                    + kA
                    + " snow "
                    + snowA
                    + ", lower top "
                    + precB
                    + " "
                    + kB
                    + " snow "
                    + snowB);
        } finally {
            HeightWeather.unregister(DIM);
        }
    }

    /** Площадка из камня на всю колонку на высоте y, над ней воздух до top */
    private void platform(int x0, int z0, int y, int top) {
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                w.setBlock(x0 + dx, y, z0 + dz, Blocks.stone, 0, 2);
                for (int yy = y + 1; yy <= top; yy++) {
                    if (CubicWorlds.peekBlock(w, x0 + dx, yy, z0 + dz) != Blocks.air) {
                        w.setBlock(x0 + dx, yy, z0 + dz, Blocks.air, 0, 2);
                    }
                }
            }
        }
    }

    /** Правило спавна по высоте: ведьмы только на −2000…−1000 (выбор и настоящий спавн) */
    private void heightSpawnRules() {
        RootsCubicGenerator.spawnMobs = true;
        HeightSpawns.Rule rule = HeightSpawns.rule(EntityWitch.class, EnumCreatureType.monster)
            .weight(100)
            .between(-2000, -1000)
            .replace()
            .only()
            .register();
        try {
            int x = X0 + 8, z = Z0 + 8;
            int inWitch = 0, aboveWitch = 0, aboveAny = 0, belowWitch = 0;
            for (int i = 0; i < 2000; i++) {
                BiomeGenBase.SpawnListEntry a = HeightSpawns.pick(w, EnumCreatureType.monster, x, -1500, z);
                inWitch += a != null && a.entityClass == EntityWitch.class ? 1 : 0;
                BiomeGenBase.SpawnListEntry b = HeightSpawns.pick(w, EnumCreatureType.monster, x, -600, z);
                if (b != null) {
                    aboveAny++;
                    aboveWitch += b.entityClass == EntityWitch.class ? 1 : 0;
                }
                BiomeGenBase.SpawnListEntry c = HeightSpawns.pick(w, EnumCreatureType.monster, x, -2001, z);
                belowWitch += c != null && c.entityClass == EntityWitch.class ? 1 : 0;
            }
            boolean biomeWitch = false;
            for (Object o : w.getChunkProvider()
                .getPossibleCreatures(EnumCreatureType.monster, x, -600, z)) {
                biomeWitch |= ((BiomeGenBase.SpawnListEntry) o).entityClass == EntityWitch.class;
            }
            t.check(
                "height spawn rule: witch picked only in -2000..-1000",
                inWitch == 2000 && aboveAny > 0 && aboveWitch == 0 && belowWitch == 0,
                "in range witch " + inWitch
                    + "/2000, at -600 picks "
                    + aboveAny
                    + " (witch "
                    + aboveWitch
                    + ", biome list has witch "
                    + biomeWitch
                    + "), at -2001 witch "
                    + belowWitch);
            // Настоящий спавн на глубине −1500
            move(X0 + 8.5, -1500, Z0 + 8.5);
            long spawned0 = cw.spawner.spawned;
            for (int i = 0; i < 400; i++) {
                tick(false, true);
                CubicHooks.spawnMobs(cw, true, false, false);
            }
            int witches = 0, others = 0, witchesOut = 0;
            for (Object o : w.loadedEntityList) {
                if (o instanceof EntityWitch) {
                    witches++;
                    double y = ((Entity) o).posY;
                    witchesOut += y < -2000 || y >= -999 ? 1 : 0;
                } else if (o instanceof IMob) {
                    others++;
                }
            }
            t.check(
                "height spawn rule: witches spawn at depth -1500, only witches, none outside the range",
                witches > 0 && others == 0 && witchesOut == 0,
                "witches " + witches
                    + " (outside "
                    + witchesOut
                    + "), other hostile "
                    + others
                    + ", spawned +"
                    + (cw.spawner.spawned - spawned0));
        } finally {
            HeightSpawns.unregister(rule);
            RootsCubicGenerator.spawnMobs = false;
            for (Object o : w.loadedEntityList) {
                if (o instanceof IMob) {
                    ((Entity) o).setDead();
                }
            }
            tick(false, true);
            move(X0 + 8.5, Y0, Z0 + 8.5);
        }
    }

    /** Тикеты: колонка с тайлами держит их кубы ±1 (не больше 64); forceCube держит куб; без тикета — выгрузка */
    private void tickets() {
        Object mod = Loader.instance()
            .getIndexedModList()
            .get(ExtendedHeightMod.MODID)
            .getMod();
        ForgeChunkManager.setForcedChunkLoadingCallback(mod, (tickets, world) -> {});
        ForgeChunkManager.Ticket ticket = ForgeChunkManager.requestTicket(mod, w, ForgeChunkManager.Type.NORMAL);
        t.check("forge ticket for the test", ticket != null, "null");
        if (ticket == null) {
            return;
        }
        // Колонка A: сундуки в двух кубах; колонка B: тайлы в 40 кубах (сверх предела 64 с соседями)
        int ax = (X0 >> 4) + 1, az = (Z0 >> 4) + 1, bx = ax + 1, bz = az;
        int[] aCys = { (Y0 >> 4) - 2, (Y0 >> 4) + 2 };
        for (int cy : aCys) {
            w.setBlock((ax << 4) + 3, (cy << 4) + 5, (az << 4) + 3, Blocks.chest, 0, 3);
        }
        List<Integer> bCys = new ArrayList<>();
        for (int k = 0; k < 40; k++) {
            int cy = (Y0 >> 4) - 60 + 3 * k;
            cw.provideCube(bx, cy, bz);
            w.setBlock((bx << 4) + 3, (cy << 4) + 5, (bz << 4) + 3, Blocks.chest, 0, 3);
            bCys.add(cy);
        }
        int forcedCy = 200;
        ForgeChunkManager.forceChunk(ticket, new ChunkCoordIntPair(ax, az));
        ForgeChunkManager.forceChunk(ticket, new ChunkCoordIntPair(bx, bz));
        CubicWorlds.forceCube(ticket, ax, forcedCy, az);
        // Игрок далеко: всё, кроме удерживаемого, выгружается
        move(X0 + 8.5 + 16 * 40, Y0, Z0 + 8.5);
        for (int i = 0; i < 100; i++) {
            tick(false, false);
        }
        CubicColumn a = cw.peekColumn(ax, az), b = cw.peekColumn(bx, bz);
        boolean aOk = a != null;
        for (int cy : aCys) {
            for (int d = -1; d <= 1; d++) {
                aOk &= CubicWorlds.isCubeLoaded(w, ax, cy + d, az);
            }
        }
        boolean forcedLoaded = CubicWorlds.isCubeLoaded(w, ax, forcedCy, az);
        int aCount = a == null ? -1 : a.cubeCount();
        int bCount = b == null ? -1 : b.cubeCount();
        t.check(
            "ticket keeps tile cubes and their neighbours ±1 and the forceCube cube, nothing else",
            aOk && forcedLoaded && aCount == 7 && bCount == CubicTickets.MAX_PER_COLUMN && cw.tickets.overLimit > 0,
            "column A cubes " + aCount
                + " (want 7), forced cube "
                + forcedLoaded
                + ", column B cubes "
                + bCount
                + " (limit "
                + CubicTickets.MAX_PER_COLUMN
                + "), "
                + cw.tickets.stats());
        CubicWorlds.unforceCube(ticket, ax, forcedCy, az);
        ForgeChunkManager.releaseTicket(ticket);
        for (int i = 0; i < 60; i++) {
            tick(false, false);
        }
        t.check(
            "without the ticket the cubes unload",
            !CubicWorlds.isCubeLoaded(w, ax, forcedCy, az) && !CubicWorlds.isCubeLoaded(w, ax, aCys[0], az),
            "forced cube loaded " + CubicWorlds.isCubeLoaded(w, ax, forcedCy, az));
        move(X0 + 8.5, Y0, Z0 + 8.5);
    }

    /** Подсказка поверхности «корней∞»: доля столбиков, где над y = 250 нет непрозрачного до верха 1023 */
    private void hintCheck() {
        RootsCubicGenerator g = (RootsCubicGenerator) w.theChunkProviderServer.currentChunkProvider;
        int cx0 = 102_528 >> 4, cz0 = 16_384 >> 4;
        int columns = 0, open = 0;
        long t0 = System.nanoTime();
        int topCy = (RootsCubicGenerator.TOP_CUBE_EXCL) - 1;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                boolean[] covered = new boolean[256];
                for (int cy = topCy; cy >= 250 >> 4; cy--) {
                    Cube c = cw.peekCube(cx0 + dx, cy, cz0 + dz);
                    if (c == null) {
                        c = cw.provideCube(cx0 + dx, cy, cz0 + dz);
                    }
                    if (c == null || c.storage() == null) {
                        continue;
                    }
                    for (int i = 0; i < 256; i++) {
                        if (!covered[i] && c.isOpaqueColumn(i & 15, i >> 4)) {
                            covered[i] = true;
                        }
                    }
                }
                for (boolean b : covered) {
                    columns++;
                    if (!b) {
                        open++;
                    }
                }
            }
        }
        t.info(
            String.format(
                Locale.ROOT,
                "cubic-world: roots hint check at x 102528, z 16384: %d of %d columns open to the sky from y 250 to 1023 (%.1f %%), %.0f ms; generator %s",
                open,
                columns,
                100.0 * open / Math.max(1, columns),
                (System.nanoTime() - t0) / 1e6,
                g.getClass()
                    .getSimpleName()));
    }
    // ---- C7: окно 0…255 для чужих модов (проект, 8.1) и предел Y ----

    /** Ответы вызовов таблицы 8.1 у точки на y = 3000 (над корнями всё пусто) */
    private void windowContract() {
        move(X0 + 8.5, Y0, Z0 + 8.5);
        // Свободная колонка вдали от шахт, часов и сундуков других сценариев
        int x = X0 - 40, z = Z0 - 40;
        net.minecraft.world.chunk.Chunk ch = w.getChunkFromBlockCoords(x, z);
        boolean heights = w.getHeight() == 256 && w.provider.getHeight() == 256 && w.provider.getActualHeight() == 256;
        t.check(
            "8.1: World.getHeight, WorldProvider.getHeight and getActualHeight are 256",
            heights,
            w.getHeight() + "/" + w.provider.getHeight() + "/" + w.provider.getActualHeight());
        // Точка y = 3020: блок ставится и читается, видна правда о небе и осадках
        int top = Y0 + 20;
        w.setBlock(x, top, z, Blocks.stone, 0, 3);
        boolean placed = w.getBlock(x, top, z) == Blocks.stone;
        boolean sky = w.canBlockSeeTheSky(x + 4, Y0 + 5, z) && !w.canBlockSeeTheSky(x, Y0 + 5, z);
        int rain = w.getPrecipitationHeight(x, z), solid = w.getTopSolidOrLiquidBlock(x, z);
        t.check(
            "8.1: getBlock/setBlock at y 3020, canBlockSeeTheSky, getPrecipitationHeight, getTopSolidOrLiquidBlock tell the truth",
            placed && sky && rain == top + 1 && solid == top + 1,
            "placed " + placed
                + ", sky "
                + sky
                + ", precipitation "
                + rain
                + ", top solid "
                + solid
                + ", expected "
                + (top + 1));
        int hv = w.getHeightValue(x, z), seg = ch.getTopFilledSegment();
        int[] hm = ch.heightMap;
        int hmMin = Integer.MAX_VALUE, hmMax = Integer.MIN_VALUE;
        for (int v : hm) {
            hmMin = Math.min(hmMin, v);
            hmMax = Math.max(hmMax, v);
        }
        t.check(
            "8.1: getHeightValue and heightMap inside 0..256, getTopFilledSegment inside 0..240, storage array is the 16-section window",
            hv >= 0 && hv <= 256
                && hmMin >= 0
                && hmMax <= 256
                && seg >= 0
                && seg <= 240
                && (seg & 15) == 0
                && ch.getBlockStorageArray().length == 16
                && ch.entityLists.length == 16,
            "height " + hv
                + ", heightMap "
                + hmMin
                + ".."
                + hmMax
                + ", top segment "
                + seg
                + ", storage "
                + ch.getBlockStorageArray().length
                + ", entity lists "
                + ch.entityLists.length);
        int farCy = 1_000_000;
        boolean exists = w.blockExists(x, Y0, z) && !w.blockExists(x, farCy << 4, z)
            && w.checkChunksExist(x, Y0 - 4, z, x, Y0 + 4, z)
            && !w.checkChunksExist(x, Y0, z, x, Y0 + 4000, z);
        t.check(
            "8.1: blockExists and checkChunksExist answer 'are the cubes loaded'",
            exists && cw.peekCube(x >> 4, farCy, z >> 4) == null,
            exists);
        double voidY = CubicHooks.voidY(cw);
        t.check("8.1: death in the void only 64 blocks below the Y limit", voidY == cw.minCubeY * 16.0 - 64, voidY);
        w.setBlock(x, top, z, Blocks.air, 0, 3);
        String wide = io.github.extendedheight.net.ShortYPackets.roundTripCheck();
        t.check("C7: S24, S35, S33, S0A and C12 with y = 5 000 000 survive write and read", wide == null, wide);
    }

    /** Предел Y сверху: сущность за ним удаляется, игрок встаёт под границу */
    private void yLimit() {
        int topY = cw.maxCubeYExcl << 4;
        long rem0 = cw.limitRemovals, cl0 = cw.limitClamps;
        EntityPig pig = new EntityPig(w);
        pig.setLocationAndAngles(X0 + 8.5, topY + 10, Z0 + 8.5, 0, 0);
        pig.forceSpawn = true;
        w.spawnEntityInWorld(pig);
        for (int i = 0; i < 5; i++) {
            tick(false, true);
        }
        double px = player.posX, py = player.posY, pz = player.posZ;
        player.setPosition(px, topY + 5, pz);
        CubicHooks.enforceTopLimit(cw, player);
        double clamped = player.posY;
        player.setPosition(px, py, pz);
        t.check(
            "Y limit: an entity above the limit is removed, a player is put back 2 blocks below it",
            pig.isDead && cw.limitClamps > cl0 && clamped == topY - 2,
            "pig dead " + pig.isDead + ", removals +" + (cw.limitRemovals - rem0) + ", player y " + clamped);
    }
}

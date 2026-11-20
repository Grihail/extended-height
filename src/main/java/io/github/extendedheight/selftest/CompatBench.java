package io.github.extendedheight.selftest;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.ConcurrentLinkedQueue;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.MathHelper;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.gen.CubicWorlds;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.YBounds;
import io.github.extendedheight.core.cubic.CubicColumn;
import io.github.extendedheight.core.cubic.CubicWorld;
import io.github.extendedheight.selftest.bench2048.RootsCubicWorldType;

/** Фаза compat: стенд совместимости — мир Default, игрок в воздухе, скриншоты через waitSeconds, выход */
public final class CompatBench {

    private static final int SETTLE_TICKS = 100;

    private final SelfTest report;
    private final int waitTicks;
    private final int shots;
    private final long seed;
    private final ConcurrentLinkedQueue<Runnable> serverTasks = new ConcurrentLinkedQueue<>();
    private int step;
    private int stepTicks;
    private int ticks;
    private int shot;
    private boolean done;

    private CompatBench(SelfTest report, int waitSeconds, int shots, long seed) {
        this.report = report;
        this.seed = seed;
        this.waitTicks = waitSeconds * 20;
        this.shots = shots;
    }

    static void start(SelfTest report, int waitSeconds, int shots, long seed) {
        Minecraft.getMinecraft().gameSettings.pauseOnLostFocus = false;
        for (ModContainer mod : Loader.instance()
            .getActiveModList()) {
            report.info("mod " + mod.getModId() + " " + mod.getVersion());
        }
        FMLCommonHandler.instance()
            .bus()
            .register(new CompatBench(report, waitSeconds, shots, seed));
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        Runnable task;
        while (event.phase == TickEvent.Phase.END && (task = serverTasks.poll()) != null) {
            task.run();
        }
    }

    @SubscribeEvent
    public void onTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || done) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        ticks++;
        stepTicks++;
        try {
            if (runStep(mc)) {
                step++;
                stepTicks = 0;
            }
        } catch (Throwable t) {
            ExtendedHeightMod.LOG.error("Compat bench crashed in step {}", step, t);
            report.check("compat step " + step + " without exception", false, t);
            finish(mc);
        }
    }

    private boolean runStep(Minecraft mc) {
        if (CUBIC) {
            return cubicStep(mc);
        }
        switch (step) {
            case 0:
                if (mc.currentScreen == null || ticks < 20) {
                    return false;
                }
                report.info("opening a Default singleplayer world, seed " + seed);
                mc.launchIntegratedServer(
                    "eh-compat",
                    "eh-compat",
                    new WorldSettings(seed, WorldSettings.GameType.CREATIVE, true, false, WorldType.DEFAULT));
                return true;
            case 1:
                if (mc.theWorld == null || mc.thePlayer == null || stepTicks < SETTLE_TICKS) {
                    return false;
                }
                report.info("client world range " + ExtendedHeight.getRange(mc.theWorld));
                report.info("render distance " + mc.gameSettings.renderDistanceChunks);
                // Игрок над рельефом, взгляд к горизонту
                serverTasks.add(() -> {
                    EntityPlayerMP p = (EntityPlayerMP) mc.getIntegratedServer()
                        .getConfigurationManager().playerEntityList.get(0);
                    p.capabilities.isFlying = true;
                    p.sendPlayerAbilities();
                    p.playerNetServerHandler.setPlayerLocation(p.posX, 160, p.posZ, 0F, 15F);
                });
                return true;
            default:
                if (stepTicks < waitTicks / shots) {
                    return false;
                }
                shot++;
                mc.thePlayer.rotationPitch = 15F;
                ScreenShotHelper.saveScreenshot(
                    mc.mcDataDir,
                    "compat-" + shot + ".png",
                    mc.displayWidth,
                    mc.displayHeight,
                    mc.getFramebuffer());
                report.info(
                    "screenshot compat-" + shot
                        + ".png at t="
                        + ticks / 20
                        + " s, player y "
                        + (int) mc.thePlayer.posY);
                if (shot >= shots) {
                    finish(mc);
                }
                return true;
        }
    }

    private void finish(Minecraft mc) {
        done = true;
        report.check("compat bench reached the end", CUBIC ? cubicDone : shot >= shots, CUBIC ? cubicDone : shot);
        if (mc.theWorld != null) {
            mc.theWorld.sendQuittingDisconnectingPacket();
            mc.loadWorld(null);
            mc.displayGuiScreen(new GuiMainMenu());
        }
        report.writeReport();
        mc.shutdown();
    }
    // ---- C7: кубический мир «Корни ∞» в сборке с модами (BTTF, waterlogging) ----

    /** compatWorld=cubic: два запуска — write (мир, блоки, теги) и verify (после перезапуска) */
    private static final boolean CUBIC = "cubic".equals(SelfTest.property("compatWorld", "default"));
    private static final String STAGE = SelfTest.property("compatStage", "write");
    private static final String WORLD = "eh-compat-cubic";
    /** Высота блока с водой и высота кровати в окне 0…255 */
    private static final int WL_Y = 5000, BED_Y = 100;
    private static final String WL_API = "io.github.waterlogging.api.WaterloggingAPI";
    private static final String BTTF_POIS = "com.futureold.entity.Pois";
    private static final Class<?>[] WXYZ = { World.class, int.class, int.class, int.class };
    private volatile boolean cubicDone;
    private volatile boolean serverStepDone;

    private boolean cubicStep(Minecraft mc) {
        if (step > 0 && mc.theWorld != null && mc.currentScreen != null) {
            // Меню паузы (окно без фокуса) останавливает сервер встроенной игры: закрываем
            mc.gameSettings.pauseOnLostFocus = false;
            mc.displayGuiScreen(null);
        }
        switch (step) {
            case 0:
                if (mc.currentScreen == null || ticks < 20) {
                    return false;
                }
                if ("write".equals(STAGE)) {
                    WorldType type = RootsCubicWorldType.register();
                    report.info("compat cubic write: new " + type.getWorldTypeName() + " world, seed " + seed);
                    mc.launchIntegratedServer(
                        WORLD,
                        WORLD,
                        new WorldSettings(seed, WorldSettings.GameType.CREATIVE, false, false, type));
                } else {
                    report.info("compat cubic verify: reopening " + WORLD + " after a restart");
                    mc.launchIntegratedServer(WORLD, WORLD, null);
                }
                return true;
            case 1:
                if (mc.theWorld == null || mc.thePlayer == null || stepTicks < SETTLE_TICKS) {
                    return false;
                }
                report.check("compat cubic: the world opens and is cubic", YBounds.isCubic(mc.theWorld), mc.theWorld);
                serverTasks.add(() -> {
                    try {
                        if ("write".equals(STAGE)) {
                            cubicWrite(mc);
                        } else {
                            cubicVerify(mc);
                        }
                    } catch (Throwable t) {
                        ExtendedHeightMod.LOG.error("Compat cubic stage {} failed", STAGE, t);
                        report.check("compat cubic " + STAGE + " without exception", false, t);
                    }
                    serverStepDone = true;
                });
                return true;
            default:
                if (!serverStepDone) {
                    return false;
                }
                cubicDone = true;
                ScreenShotHelper.saveScreenshot(
                    mc.mcDataDir,
                    "compat-cubic-" + STAGE + ".png",
                    mc.displayWidth,
                    mc.displayHeight,
                    mc.getFramebuffer());
                finish(mc);
                return true;
        }
    }

    private static File marker(Minecraft mc) {
        return new File(mc.mcDataDir, "eh-compat-cubic.txt");
    }

    /** Статический метод мода по рефлексии; null — мода нет */
    private static Object call(String cls, String name, Class<?>[] types, Object... args) {
        try {
            return Class.forName(cls)
                .getMethod(name, types)
                .invoke(null, args);
        } catch (ClassNotFoundException e) {
            return null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(cls + "." + name, e);
        }
    }

    /** Блок, который waterlogging умеет заливать */
    private static Block waterloggable() {
        Block[] candidates = { Blocks.oak_stairs, Blocks.fence, Blocks.glass_pane, Blocks.iron_bars, Blocks.stone_slab,
            Blocks.ladder };
        for (Block b : candidates) {
            Object ok = call(WL_API, "canWaterlog", new Class<?>[] { Block.class, int.class }, b, 0);
            if (Boolean.TRUE.equals(ok)) {
                return b;
            }
        }
        return null;
    }

    private static CubicWorld cubicOf(WorldServer ws) {
        return (CubicWorld) ((ICubicWorld) ws).eh$cubic();
    }

    /** Данные модов колонки: корень записи с Level (моды пишут и в корень, и в Level) */
    private static NBTTagCompound levelOf(CubicWorld cw, int x, int z) {
        CubicColumn col = cw.peekColumn(x >> 4, z >> 4);
        if (col == null || col.modsRoot == null) {
            return null;
        }
        NBTTagCompound all = (NBTTagCompound) col.modsRoot.getCompoundTag("Level")
            .copy();
        for (Object k : col.modsRoot.func_150296_c()) {
            if (!"Level".equals(k)) {
                all.setTag((String) k, col.modsRoot.getTag((String) k));
            }
        }
        return all;
    }

    /** Первый запуск: блок с водой на y 5000, кровать в окне, запись мира, теги модов в записи колонки */
    private void cubicWrite(Minecraft mc) throws IOException, net.minecraft.world.MinecraftException {
        WorldServer ws = mc.getIntegratedServer()
            .worldServerForDimension(0);
        CubicWorld cw = cubicOf(ws);
        EntityPlayerMP p = (EntityPlayerMP) mc.getIntegratedServer()
            .getConfigurationManager().playerEntityList.get(0);
        int x = MathHelper.floor_double(p.posX) + 3, z = MathHelper.floor_double(p.posZ) + 3;
        cw.provideCube(x >> 4, WL_Y >> 4, z >> 4);
        cw.provideCube(x >> 4, BED_Y >> 4, z >> 4);
        cw.provideCube(x >> 4, BED_Y >> 4, (z + 1) >> 4);
        Block b = waterloggable();
        report.info("compat cubic: waterloggable block " + (b == null ? "none" : b.getUnlocalizedName()));
        boolean wl = false;
        if (b != null) {
            ws.setBlock(x, WL_Y, z, b, 0, 3);
            Object set = call(
                WL_API,
                "setWaterlogged",
                new Class<?>[] { World.class, int.class, int.class, int.class, boolean.class },
                ws,
                x,
                WL_Y,
                z,
                true);
            wl = Boolean.TRUE.equals(call(WL_API, "isWaterlogged", WXYZ, ws, x, WL_Y, z));
            report.info("compat cubic: setWaterlogged " + set + ", isWaterlogged " + wl);
        }
        report.check("compat cubic: waterlogged block placed at y " + WL_Y, wl, wl);
        // Кровать: точка интереса жителей BTTF в окне 0…255
        ws.setBlock(x, BED_Y, z, Blocks.bed, 0, 3);
        ws.setBlock(x, BED_Y, z + 1, Blocks.bed, 8, 3);
        call(BTTF_POIS, "blockChanged", WXYZ, ws, x, BED_Y, z);
        call(BTTF_POIS, "blockChanged", WXYZ, ws, x, BED_Y, z + 1);
        Object poi = call(BTTF_POIS, "get", WXYZ, ws, x, BED_Y, z);
        Object poi2 = call(BTTF_POIS, "get", WXYZ, ws, x, BED_Y, z + 1);
        boolean hasPoi = poi != null || poi2 != null;
        report.info("compat cubic: BTTF point of interest at the bed: " + hasPoi);
        ws.saveAllChunks(true, null);
        NBTTagCompound level = levelOf(cw, x, z);
        boolean wlTag = level != null && level.hasKey("Waterlogging");
        boolean poiTag = level != null && level.hasKey("futureold:Pois");
        report.check(
            "compat cubic: mod tags are written to the column record (Waterlogging, futureold:Pois)",
            wlTag && (poiTag || !hasPoi),
            "Waterlogging " + wlTag
                + ", futureold:Pois "
                + poiTag
                + ", level keys "
                + (level == null ? "none" : level.func_150296_c()));
        String line = x + " " + z + " " + (b == null ? -1 : Block.getIdFromBlock(b)) + " " + hasPoi;
        Files.write(marker(mc).toPath(), line.getBytes(StandardCharsets.UTF_8));
    }

    /** Второй запуск: мир открылся, блок с водой на y 5000 и точка BTTF на месте, теги прочитаны */
    private void cubicVerify(Minecraft mc) throws IOException {
        String[] m = new String(Files.readAllBytes(marker(mc).toPath()), StandardCharsets.UTF_8).trim()
            .split(" ");
        int x = Integer.parseInt(m[0]), z = Integer.parseInt(m[1]), id = Integer.parseInt(m[2]);
        boolean hadPoi = Boolean.parseBoolean(m[3]);
        WorldServer ws = mc.getIntegratedServer()
            .worldServerForDimension(0);
        CubicWorld cw = cubicOf(ws);
        boolean loaded = CubicWorlds.loadCube(ws, x >> 4, WL_Y >> 4, z >> 4);
        Block at = CubicWorlds.peekBlock(ws, x, WL_Y, z);
        boolean wl = Boolean.TRUE.equals(call(WL_API, "isWaterlogged", WXYZ, ws, x, WL_Y, z));
        report.check(
            "compat cubic: after a restart the block at y " + WL_Y + " is there and still waterlogged",
            loaded && id >= 0 && Block.getIdFromBlock(at) == id && wl,
            "cube loaded " + loaded + ", block " + at.getUnlocalizedName() + ", waterlogged " + wl);
        NBTTagCompound level = levelOf(cw, x, z);
        Object poi = call(BTTF_POIS, "get", WXYZ, ws, x, BED_Y, z);
        Object poi2 = call(BTTF_POIS, "get", WXYZ, ws, x, BED_Y, z + 1);
        boolean poiTag = level != null && level.hasKey("futureold:Pois");
        report.check(
            "compat cubic: after a restart mod tags are read back (Waterlogging, futureold:Pois)",
            level != null && level.hasKey("Waterlogging") && (!hadPoi || poiTag),
            "level keys " + (level == null ? "none" : level.func_150296_c()));
        // BTTF строит точки заново по блокам окна при загрузке колонки: без загруженного окна их не находит
        boolean windowLoaded = CubicWorlds.isCubeLoaded(ws, x >> 4, BED_Y >> 4, z >> 4);
        report.info(
            "compat cubic: BTTF point of interest after a restart: before " + hadPoi
                + ", now "
                + (poi != null || poi2 != null)
                + ", window cube of the bed loaded "
                + windowLoaded);
    }
}

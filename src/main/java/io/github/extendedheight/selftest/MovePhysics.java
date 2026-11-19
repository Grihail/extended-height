package io.github.extendedheight.selftest;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Queue;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovementInput;
import net.minecraft.world.WorldServer;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** C6: движение игрока на клиенте — падение, прыжок, шаг, бег, плавание, лестница, полёт — на разных высотах */
final class MovePhysics {

    /** Ход одного опыта на высоте: этапы по порядку */
    private enum Step {
        TELEPORT,
        BUILD,
        FALL,
        JUMP,
        WALK,
        SPRINT,
        SWIM,
        LADDER,
        FLY_UP,
        FLY,
        NEXT
    }

    /** Ввод игрока от стенда: ваниль читает его каждый тик */
    private static final class Input extends MovementInput {

        @Override
        public void updatePlayerMoveState() {}
    }

    private final SelfTest report;
    private final Queue<Runnable> serverTasks;
    private final int[] heights;
    private final String world;
    private int index;
    private Step step = Step.TELEPORT;
    private int t;
    private double x0, z0;
    private int h;
    private final Input input = new Input();
    private MovementInput saved;
    private double startY, startZ, maxY;
    // ---- результаты высоты ----
    private double fall20 = Double.NaN, jump = Double.NaN, walk = Double.NaN, sprint = Double.NaN, swim = Double.NaN,
        ladder = Double.NaN, flyUp = Double.NaN, fly = Double.NaN;
    private int landTicks = -1;
    /** Ответ сервера: кубы арены загружены */
    private volatile boolean arenaReady, arenaCheck;
    final List<String> lines = new ArrayList<>();
    boolean done;

    MovePhysics(SelfTest report, Queue<Runnable> serverTasks, int[] heights, String world) {
        this.report = report;
        this.serverTasks = serverTasks;
        this.heights = heights;
        this.world = world;
    }

    /** Падение с места за 20 тиков по ванильной формуле (движение, затем −0,08 и ×0,98) */
    static double vanillaFall20() {
        double v = 0, y = 0;
        for (int i = 0; i < 20; i++) {
            y += v;
            v = (v - 0.08) * 0.98;
        }
        return -y;
    }

    /** Наибольшая высота прыжка по ванильной формуле (начальная скорость 0,42) */
    static double vanillaJump() {
        double v = 0.42, y = 0, max = 0;
        for (int i = 0; i < 20; i++) {
            y += v;
            max = Math.max(max, y);
            v = (v - 0.08) * 0.98;
        }
        return max;
    }

    private void go(Step next) {
        step = next;
        t = 0;
    }

    /** Положение (y — ноги) и скорость игрока: стенд ставит его сам */
    private static void put(EntityClientPlayerMP p, double x, double feet, double z, float yaw) {
        // posY клиентского игрока — на yOffset выше ног
        double y = feet + p.yOffset;
        p.setPositionAndRotation(x, y, z, yaw, 0);
        p.prevPosX = p.lastTickPosX = x;
        p.prevPosY = p.lastTickPosY = y;
        p.prevPosZ = p.lastTickPosZ = z;
        p.motionX = p.motionY = p.motionZ = 0;
        p.fallDistance = 0;
    }

    private void reset(EntityClientPlayerMP p, boolean flying) {
        input.moveForward = 0;
        input.moveStrafe = 0;
        input.jump = false;
        input.sneak = false;
        p.setSprinting(false);
        p.noClip = false;
        p.capabilities.isFlying = flying;
    }

    /** Арена на сервере: воздух 13×13×40 над каменным полом, бассейн 3×3×3 и лестница на стене */
    private void build(int x, int y, int z) {
        serverTasks.add(() -> {
            WorldServer w = MinecraftServer.getServer()
                .worldServerForDimension(0);
            for (int dx = -6; dx <= 6; dx++) {
                for (int dz = -6; dz <= 6; dz++) {
                    for (int dy = -4; dy <= 40; dy++) {
                        w.setBlock(x + dx, y + dy, z + dz, dy <= 0 ? Blocks.stone : Blocks.air, 0, 2);
                    }
                }
            }
            for (int dx = 2; dx <= 4; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dy = -2; dy <= 0; dy++) {
                        w.setBlock(x + dx, y + dy, z + dz, Blocks.water, 0, 2);
                    }
                }
            }
            for (int dy = 1; dy <= 20; dy++) {
                w.setBlock(x - 5, y + dy, z, Blocks.stone, 0, 2);
                // Лестница на восточной стороне стены: meta 5
                w.setBlock(x - 4, y + dy, z, Blocks.ladder, 5, 2);
            }
        });
    }

    void step(Minecraft mc) {
        EntityClientPlayerMP p = mc.thePlayer;
        if (done || p == null) {
            return;
        }
        if (saved == null) {
            saved = p.movementInput;
        }
        t++;
        switch (step) {
            case TELEPORT:
                if (t == 1) {
                    h = heights[index];
                    arenaReady = false;
                    x0 = 30_000.5 + 1024 * index;
                    z0 = 16_384.5;
                    p.movementInput = input;
                    reset(p, true);
                    p.noClip = true;
                }
                put(p, x0, h + 5, z0, 0);
                p.noClip = true;
                Object cubic = ((ICubicWorld) mc.theWorld).eh$cubic();
                boolean ready = cubic == null ? !mc.theWorld.getChunkFromBlockCoords((int) x0, (int) z0)
                    .isEmpty() : CubicHooks.aroundLoaded(cubic, x0, h, z0);
                if (t % 20 == 0 && !arenaCheck) {
                    // Сервер проверяет сам, в своём потоке: чтение его таблиц из клиента — гонка
                    arenaCheck = true;
                    serverTasks.add(() -> {
                        arenaReady = arenaLoadedOnServer();
                        arenaCheck = false;
                    });
                }
                if (ready && t > 100 && arenaReady) {
                    arenaReady = false;
                    build(MathHelper.floor_double(x0), h, MathHelper.floor_double(z0));
                    go(Step.BUILD);
                } else if (t > 1200) {
                    report.check("physics y=" + h + ": arena area loaded", false, "timeout");
                    go(Step.NEXT);
                }
                return;
            case BUILD:
                put(p, x0, h + 5, z0, 0);
                // Арена пришла клиенту: пол, вода и лестница на месте
                int bx = MathHelper.floor_double(x0), bz = MathHelper.floor_double(z0);
                boolean arrived = mc.theWorld.getBlock(bx, h, bz - 5) == Blocks.stone
                    && mc.theWorld.getBlock(bx + 3, h - 1, bz) == Blocks.water
                    && mc.theWorld.getBlock(bx - 4, h + 1, bz) == Blocks.ladder
                    && mc.theWorld.getBlock(bx, h + 30, bz) == Blocks.air;
                if (t >= 40 && arrived || t >= 600) {
                    if (!arrived) {
                        String client = mc.theWorld.getBlock(bx, h, bz - 5)
                            .getUnlocalizedName() + " "
                            + mc.theWorld.getBlock(bx + 3, h - 1, bz)
                                .getUnlocalizedName()
                            + " "
                            + mc.theWorld.getBlock(bx - 4, h + 1, bz)
                                .getUnlocalizedName()
                            + " "
                            + mc.theWorld.getBlock(bx, h + 30, bz)
                                .getUnlocalizedName();
                        final int fh = h;
                        serverTasks.add(() -> {
                            WorldServer w = MinecraftServer.getServer()
                                .worldServerForDimension(0);
                            report.info(
                                "physics y=" + fh
                                    + " server blocks: "
                                    + io.github.extendedheight.api.gen.CubicWorlds.peekBlock(w, bx, fh, bz - 5)
                                        .getUnlocalizedName()
                                    + " "
                                    + io.github.extendedheight.api.gen.CubicWorlds.peekBlock(w, bx + 3, fh - 1, bz)
                                        .getUnlocalizedName()
                                    + " "
                                    + io.github.extendedheight.api.gen.CubicWorlds.peekBlock(w, bx - 4, fh + 1, bz)
                                        .getUnlocalizedName()
                                    + " "
                                    + io.github.extendedheight.api.gen.CubicWorlds.peekBlock(w, bx, fh + 30, bz)
                                        .getUnlocalizedName()
                                    + "; world "
                                    + (((ICubicWorld) w)
                                        .eh$cubic() instanceof io.github.extendedheight.core.cubic.CubicWorld
                                            ? ((io.github.extendedheight.core.cubic.CubicWorld) ((ICubicWorld) w)
                                                .eh$cubic()).stats()
                                            : "fixed"));
                        });
                        report
                            .check("physics y=" + h + ": arena arrived at the client", false, "client sees " + client);
                    }
                    reset(p, false);
                    put(p, x0, h + 31, z0, 0);
                    go(Step.FALL);
                }
                return;
            case FALL:
                if (t == 20) {
                    fall20 = h + 31 + p.yOffset - p.posY;
                }
                if (p.onGround && landTicks < 0) {
                    landTicks = t;
                }
                if (landTicks >= 0 && t >= landTicks + 10 || t > 200) {
                    startY = p.posY;
                    maxY = p.posY;
                    input.jump = true;
                    go(Step.JUMP);
                }
                return;
            case JUMP:
                if (t == 2) {
                    input.jump = false;
                }
                maxY = Math.max(maxY, p.posY);
                if (t >= 30) {
                    jump = maxY - startY;
                    reset(p, false);
                    put(p, x0 - 0.0, h + 1, z0 - 5.0, 0);
                    startZ = p.posZ;
                    input.moveForward = 1;
                    go(Step.WALK);
                }
                return;
            case WALK:
            case SPRINT:
                if (step == Step.SPRINT) {
                    p.setSprinting(true);
                }
                if (t == 10) {
                    startZ = p.posZ;
                }
                if (t == 30) {
                    double v = (p.posZ - startZ) * 20 / 20.0;
                    if (step == Step.WALK) {
                        walk = v;
                        reset(p, false);
                        put(p, x0, h + 1, z0 - 5.0, 0);
                        input.moveForward = 1;
                        go(Step.SPRINT);
                    } else {
                        sprint = v;
                        reset(p, false);
                        // В бассейне у поверхности: прыжок зажат — всплытие
                        put(p, x0 + 3, h - 1.5, z0, 0);
                        startY = p.posY;
                        input.jump = true;
                        go(Step.SWIM);
                    }
                }
                return;
            case SWIM:
                if (t == 10) {
                    swim = p.posY - startY;
                    reset(p, false);
                    // Лицом на запад к лестнице
                    put(p, x0 - 4.0, h + 1, z0, 90);
                    startY = p.posY;
                    input.moveForward = 1;
                    go(Step.LADDER);
                }
                return;
            case LADDER:
                if (t == 20) {
                    ladder = p.posY - startY;
                    reset(p, true);
                    put(p, x0, h + 2, z0, 0);
                    startY = p.posY;
                    input.jump = true;
                    go(Step.FLY_UP);
                }
                return;
            case FLY_UP:
                if (t == 15) {
                    flyUp = p.posY - startY;
                    reset(p, true);
                    put(p, x0, h + 20, z0 - 5.0, 0);
                    input.moveForward = 1;
                    go(Step.FLY);
                }
                return;
            case FLY:
                if (t == 5) {
                    startZ = p.posZ;
                }
                if (t == 15) {
                    fly = (p.posZ - startZ) * 2;
                    go(Step.NEXT);
                }
                return;
            case NEXT:
                record();
                reset(p, true);
                p.noClip = true;
                index++;
                if (index >= heights.length) {
                    p.movementInput = saved;
                    done = true;
                } else {
                    go(Step.TELEPORT);
                    t = 0;
                }
                return;
            default:
        }
    }

    /** Кубы (чанки) арены загружены на сервере: стройка не уйдёт в незагруженное */
    private boolean arenaLoadedOnServer() {
        WorldServer w = MinecraftServer.getServer()
            .worldServerForDimension(0);
        int bx = MathHelper.floor_double(x0), bz = MathHelper.floor_double(z0);
        for (int x = (bx - 6) >> 4; x <= (bx + 6) >> 4; x++) {
            for (int z = (bz - 6) >> 4; z <= (bz + 6) >> 4; z++) {
                if (((ICubicWorld) w).eh$cubic() == null) {
                    if (!w.getChunkProvider()
                        .chunkExists(x, z)) {
                        return false;
                    }
                    continue;
                }
                for (int y = (h - 4) >> 4; y <= (h + 40) >> 4; y++) {
                    if (!io.github.extendedheight.api.gen.CubicWorlds.isCubeLoaded(w, x, y, z)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private void record() {
        String line = String.format(
            Locale.ROOT,
            "flight physics %s y=%d fall20=%.3f (vanilla %.3f) land_ticks=%d jump=%.3f (vanilla %.3f) walk_bps=%.2f sprint_bps=%.2f swim_up10=%.3f ladder_up20=%.3f fly_up15=%.3f fly_bps=%.2f",
            world,
            h,
            fall20,
            vanillaFall20(),
            landTicks,
            jump,
            vanillaJump(),
            walk,
            sprint,
            swim,
            ladder,
            flyUp,
            fly);
        report.benchLine(line);
        lines.add(line);
        report.check(
            "physics y=" + h + ": fall and jump as in vanilla",
            Math.abs(fall20 - vanillaFall20()) < 0.05 && Math.abs(jump - vanillaJump()) < 0.05,
            String.format(Locale.ROOT, "fall20 %.3f, jump %.3f", fall20, jump));
        report.check(
            "physics y=" + h + ": walk, sprint, swim, ladder, creative flight move",
            walk > 3.5 && walk < 5.0 && sprint > walk && swim > 0.1 && ladder > 1.5 && flyUp > 1.0 && fly > 5,
            String.format(
                Locale.ROOT,
                "walk %.2f, sprint %.2f, swim %.3f, ladder %.3f, fly up %.3f, fly %.2f",
                walk,
                sprint,
                swim,
                ladder,
                flyUp,
                fly));
        fall20 = jump = walk = sprint = swim = ladder = flyUp = fly = Double.NaN;
        landTicks = -1;
    }
}

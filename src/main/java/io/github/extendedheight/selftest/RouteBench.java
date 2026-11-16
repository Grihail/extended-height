package io.github.extendedheight.selftest;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.ChunkEvent;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.core.MixinPlugin;

/** Фаза route: игрок-бот летит по прямой, сервер меряет длительность каждого тика */
public final class RouteBench {

    /** Список модов сервера для бота: он сообщает его как свой в рукопожатии FML */
    static final String MODS_FILE = "route-mods.txt";

    private enum State {
        WAIT_PLAYER,
        WARM,
        ROUTE,
        DONE
    }

    private final SelfTest test;
    private final MinecraftServer server;
    private final double speed;
    private final int warmTicks;
    private final int routeTicks;
    private final double startX, startZ;
    private State state = State.WAIT_PLAYER;
    private EntityPlayerMP player;
    private double x, y, z;
    private int tick;
    private long tickStart;
    private long moveNanos;
    private int waitTicks;
    private final List<Double> warm = new ArrayList<>();
    private final List<double[]> route = new ArrayList<>();
    private int chunkLoads;
    /** Профайлер в начале тика и разбивка длинных тиков по этапам */
    private long[][] stagesAtStart;
    private final List<String> longTicks = new ArrayList<>();
    private int warmChunkLoads;

    private RouteBench(SelfTest test, MinecraftServer server) {
        this.test = test;
        this.server = server;
        this.speed = Double.parseDouble(SelfTest.property("speed", "10.9"));
        this.warmTicks = 20 * Integer.parseInt(SelfTest.property("warmSeconds", "20"));
        this.routeTicks = 20 * Integer.parseInt(SelfTest.property("routeSeconds", "60"));
        this.startX = Double.parseDouble(SelfTest.property("startX", "4000.5"));
        this.startZ = Double.parseDouble(SelfTest.property("startZ", "4000.5"));
    }

    static void start(SelfTest test, MinecraftServer server) throws IOException {
        try (PrintWriter out = new PrintWriter(MODS_FILE, "UTF-8")) {
            out.println("mcp=9.05");
            out.println("FML=7.99.40.1614");
            out.println("Forge=10.13.4.1614");
            for (ModContainer mod : Loader.instance()
                .getActiveModList()) {
                out.println(mod.getModId() + "=" + mod.getVersion());
            }
        }
        RouteBench bench = new RouteBench(test, server);
        FMLCommonHandler.instance()
            .bus()
            .register(bench);
        MinecraftForge.EVENT_BUS.register(bench);
        test.info(
            String.format(
                Locale.ROOT,
                "route: speed %.1f b/s, warm %d s, route %d s, start %.1f %.1f, view distance %d, profiler %s",
                bench.speed,
                bench.warmTicks / 20,
                bench.routeTicks / 20,
                bench.startX,
                bench.startZ,
                server.getConfigurationManager()
                    .getViewDistance(),
                MixinPlugin.profileWorldgen() ? "ON" : "off"));
        ExtendedHeightMod.LOG.info("route self-test server ready, waiting for the bot");
    }

    @SubscribeEvent
    public void onChunkLoad(ChunkEvent.Load event) {
        if (!event.world.isRemote && event.world.provider.dimensionId == 0) {
            if (state == State.ROUTE) {
                chunkLoads++;
            } else if (state == State.WARM) {
                warmChunkLoads++;
            }
        }
    }

    @SubscribeEvent
    public void onTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            tickStart = System.nanoTime();
            moveNanos = 0;
            if (MixinPlugin.profileWorldgen()) {
                stagesAtStart = io.github.extendedheight.core.GenProfiler.snapshot();
            }
            step();
            return;
        }
        double ms = (System.nanoTime() - tickStart) / 1e6;
        if (state == State.ROUTE && ms > 50 && stagesAtStart != null) {
            // Длинный тик: собственное время этапов профайлера за этот тик
            long[][] now = io.github.extendedheight.core.GenProfiler.snapshot();
            StringBuilder sb = new StringBuilder(String.format(Locale.ROOT, "tick %d %.1f ms:", tick, ms));
            io.github.extendedheight.core.GenProfiler.Stage[] stages = io.github.extendedheight.core.GenProfiler.Stage
                .values();
            for (int i = 0; i < stages.length; i++) {
                double d = (now[i][0] - stagesAtStart[i][0]) / 1e6;
                long c = now[i][1] - stagesAtStart[i][1];
                if (d >= 0.5) {
                    sb.append(String.format(Locale.ROOT, " %s=%.1f(%d)", stages[i].name(), d, c));
                }
            }
            longTicks.add(sb.toString());
        }
        if (state == State.WARM) {
            warm.add(ms);
        } else if (state == State.ROUTE) {
            route.add(
                new double[] { ms, moveNanos / 1e6, x,
                    io.github.extendedheight.core.gen.PregenScheduler.lastTickMs() });
        }
        tick++;
        if (state == State.WARM && tick >= warmTicks) {
            state = State.ROUTE;
            tick = 0;
        } else if (state == State.ROUTE && tick >= routeTicks) {
            state = State.DONE;
            finish();
        }
    }

    private void step() {
        switch (state) {
            case WAIT_PLAYER:
                if (server.getConfigurationManager().playerEntityList.isEmpty()) {
                    if (++waitTicks > 20 * 180) {
                        test.check("route: bot joined within 180 s", false, "no player");
                        state = State.DONE;
                        finish();
                    }
                    return;
                }
                player = (EntityPlayerMP) server.getConfigurationManager().playerEntityList.get(0);
                player.setGameType(WorldSettings.GameType.CREATIVE);
                player.capabilities.isFlying = true;
                player.sendPlayerAbilities();
                WorldServer world = server.worldServerForDimension(0);
                int top = MixinPlugin.mixinsDisabled() ? 255 : ExtendedHeight.getMaxY(world);
                x = startX;
                z = startZ;
                y = Math.min(300, top - 5);
                player.playerNetServerHandler.setPlayerLocation(x, y, z, -90, 0);
                test.info("route: bot " + player.getCommandSenderName() + " joined, flying at y " + y);
                state = State.WARM;
                tick = 0;
                return;
            case ROUTE:
                long t = System.nanoTime();
                // Полёт на +x без телепорта: позиция и подгрузка чанков, как при движении игрока
                x += speed / 20.0;
                player.setPositionAndRotation(x, y, z, -90, 0);
                server.getConfigurationManager()
                    .updatePlayerPertinentChunks(player);
                moveNanos = System.nanoTime() - t;
                return;
            default:
        }
    }

    private void finish() {
        FMLCommonHandler.instance()
            .bus()
            .unregister(this);
        MinecraftForge.EVENT_BUS.unregister(this);
        if (!route.isEmpty()) {
            double[] ticks = new double[route.size()];
            double[] moves = new double[route.size()];
            for (int i = 0; i < ticks.length; i++) {
                ticks[i] = route.get(i)[0];
                moves[i] = route.get(i)[1];
            }
            report("route_tick", ticks);
            report("route_move", moves);
            double[] w = new double[warm.size()];
            for (int i = 0; i < w.length; i++) {
                w[i] = warm.get(i);
            }
            report("warm_tick", w);
            int over50 = 0, over100 = 0;
            for (double v : ticks) {
                over50 += v > 50 ? 1 : 0;
                over100 += v > 100 ? 1 : 0;
            }
            double seconds = ticks.length / 20.0;
            test.benchLine(String.format(Locale.ROOT, "route ticks_over_50ms %d of %d", over50, ticks.length));
            test.benchLine(String.format(Locale.ROOT, "route ticks_over_100ms %d of %d", over100, ticks.length));
            test.benchLine(
                String.format(
                    Locale.ROOT,
                    "route chunk_loads %d (%.1f per s), warm %d",
                    chunkLoads,
                    chunkLoads / seconds,
                    warmChunkLoads));
            test.benchLine(
                "route pregen " + (io.github.extendedheight.core.gen.PregenScheduler.active() ? "ON" : "off")
                    + ", generated ahead "
                    + io.github.extendedheight.core.gen.PregenScheduler.generated()
                    + String.format(
                        Locale.ROOT,
                        ", chunk %.2f ms (moving average), %.0f ms in total",
                        io.github.extendedheight.core.gen.PregenScheduler.costs()[0],
                        io.github.extendedheight.core.gen.PregenScheduler.costs()[1]));
            try (PrintWriter out = new PrintWriter(new File("route-ticks.txt"), "UTF-8")) {
                out.println("# tick_ms move_ms x pregen_ms");
                for (double[] r : route) {
                    out.printf(Locale.ROOT, "%.3f %.3f %.2f %.3f%n", r[0], r[1], r[2], r[3]);
                }
            } catch (IOException e) {
                test.info("route: cannot write route-ticks.txt: " + e);
            }
            for (String l : longTicks) {
                test.info("route long " + l);
            }
            test.check("route: flew the whole route", route.size() == routeTicks, route.size());
        }
        test.writeReport();
        server.initiateShutdown();
    }

    /** p50, p90, p99, максимум и среднее, мс */
    private void report(String name, double[] values) {
        if (values.length == 0) {
            return;
        }
        double[] v = values.clone();
        Arrays.sort(v);
        double sum = 0;
        for (double d : v) {
            sum += d;
        }
        test.benchLine(
            String.format(
                Locale.ROOT,
                "route %s p50=%.2f p90=%.2f p99=%.2f max=%.2f mean=%.2f n=%d",
                name,
                v[v.length / 2],
                v[(int) (v.length * 0.9)],
                v[Math.min(v.length - 1, (int) (v.length * 0.99))],
                v[v.length - 1],
                sum / v.length,
                v.length));
    }
}

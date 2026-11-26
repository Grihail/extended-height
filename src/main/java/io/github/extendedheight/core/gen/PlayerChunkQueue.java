package io.github.extendedheight.core.gen;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;

import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.gen.IParallelDecorator;
import io.github.extendedheight.api.gen.IParallelTerrain;
import io.github.extendedheight.core.EhConfig;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * Новые чанки, которых ждёт игрок, без остановки сервера (generation.asyncPlayerChunks), как в 26.3.
 * <p>
 * Forge грузит чанки игрока через {@code ChunkProviderServer.loadChunk(x, z, callback)}: с диска — асинхронно, а
 * новый генерирует тут же, в главном потоке; при входе игрок ждёт все чанки обзора сразу (при обзоре 32 — 65×65), и
 * сервер стоит, пока не сделает последний. Здесь новый чанк мира с параллельным генератором ({@link IParallelTerrain})
 * откладывается, а каждый тик:
 * <ul>
 * <li>колонки ждущих чанков и их окрестности ({@link #AROUND}) ставятся в пул, ближние к игрокам первыми и не больше,
 * чем вмещает его кэш (никого не вытесняя);</li>
 * <li>чанк вставляется в мир, когда готовы он и его 8 соседей (загружены или готовы в пуле): вставка в 1.7.10 (свет,
 * populate других модов) трогает соседей, и незагруженный сосед тут же грузится — тогда он берёт готовую колонку, а не
 * ждёт её в очереди пула;</li>
 * <li>вставляется столько, сколько успевает остаток тика, ближние первыми; затем обратные вызовы — игрок получает
 * чанк.</li>
 * </ul>
 * Мир тот же: колонка та же, меняется только когда она вставлена.
 */
public final class PlayerChunkQueue {

    private static final long TICK_NANOS = 50_000_000L, MARGIN_NANOS = 5_000_000L, MAX_NANOS = 20_000_000L;
    /** Окрестность ждущего чанка, которую ставим в пул заранее: соседи для вставки и запас на populate */
    private static final int AROUND = 2;

    private static PlayerChunkQueue instance;

    /** Ждущие чанки по измерению: ключ колонки → обратные вызовы. Только главный поток */
    private final Map<WorldServer, Map<Long, List<Runnable>>> pending = new HashMap<>();
    private long tickStart;

    private PlayerChunkQueue() {}

    public static void serverStarting() {
        if (!EhConfig.asyncPlayerChunks || instance != null) {
            return;
        }
        instance = new PlayerChunkQueue();
        FMLCommonHandler.instance()
            .bus()
            .register(instance);
        ExtendedHeightMod.LOG.info("New chunks players wait for are made in the worker threads and sent as they are ready");
    }

    public static void serverStopped() {
        if (instance != null) {
            FMLCommonHandler.instance()
                .bus()
                .unregister(instance);
            instance = null;
        }
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    /**
     * Главный поток, {@code loadChunk(x, z, callback)} нового чанка (его нет ни в мире, ни на диске): отложить.
     * @return false — грузить как обычно
     */
    public static boolean defer(ChunkProviderServer provider, int x, int z, Runnable callback) {
        PlayerChunkQueue q = instance;
        WorldServer world = provider.worldObj;
        IChunkProvider generator = provider.currentChunkProvider;
        if (q == null || callback == null || !(generator instanceof IParallelTerrain)
            || generator instanceof IParallelDecorator || !ExtendedHeight.isExtended(world)
            || TerrainPool.executorOrNull() == null) {
            return false;
        }
        q.pending.computeIfAbsent(world, w -> new HashMap<>())
            .computeIfAbsent(key(x, z), k -> new ArrayList<>(2))
            .add(callback);
        return true;
    }

    /** Главный поток, {@code ChunkIOExecutor.dropQueuedChunkLoad}: игрок больше не ждёт чанк */
    public static void drop(World world, int x, int z, Runnable callback) {
        PlayerChunkQueue q = instance;
        if (q == null || !(world instanceof WorldServer)) {
            return;
        }
        Map<Long, List<Runnable>> m = q.pending.get(world);
        if (m == null) {
            return;
        }
        List<Runnable> callbacks = m.get(key(x, z));
        if (callbacks != null) {
            callbacks.remove(callback);
            if (callbacks.isEmpty()) {
                m.remove(key(x, z));
            }
        }
    }

    /** Сколько чанков ждут (для стенда) */
    public static int pendingCount() {
        PlayerChunkQueue q = instance;
        if (q == null) {
            return 0;
        }
        int n = 0;
        for (Map<Long, List<Runnable>> m : q.pending.values()) {
            n += m.size();
        }
        return n;
    }

    @SubscribeEvent
    public void onTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            tickStart = System.nanoTime();
            return;
        }
        long now = System.nanoTime();
        // остаток тика, но не больше MAX_NANOS (вставка с populate других модов бывает дорогой) и не меньше бюджета генерации
        long left = TICK_NANOS - (now - tickStart) - MARGIN_NANOS;
        long deadline = now + Math.max(EhConfig.tickBudgetMs * 1_000_000L, Math.min(MAX_NANOS, left));
        for (WorldServer world : MinecraftServer.getServer().worldServers) {
            Map<Long, List<Runnable>> m = pending.get(world);
            if (m != null && !m.isEmpty()) {
                serve(world, m, deadline);
            }
        }
    }

    private static void serve(WorldServer world, Map<Long, List<Runnable>> m, long deadline) {
        ChunkProviderServer provider = world.theChunkProviderServer;
        IParallelTerrain terrain = (IParallelTerrain) provider.currentChunkProvider;
        // ближние к игрокам первыми
        List<long[]> order = new ArrayList<>(m.size());
        for (Long k : m.keySet()) {
            order.add(new long[] { distance(world, (int) (k >> 32), (int) (long) k), k });
        }
        order.sort((a, b) -> Long.compare(a[0], b[0]));
        // в пул: окрестности по порядку, пока есть место в кэше
        for (long[] o : order) {
            if (!TerrainPool.hasRoom()) {
                break;
            }
            int x = (int) (o[1] >> 32), z = (int) o[1];
            for (int dx = -AROUND; dx <= AROUND && TerrainPool.hasRoom(); dx++) {
                for (int dz = -AROUND; dz <= AROUND && TerrainPool.hasRoom(); dz++) {
                    if (!provider.chunkExists(x + dx, z + dz) && !onDisk(provider, x + dx, z + dz)
                        && TerrainPool.state(world, x + dx, z + dz) == 0) {
                        TerrainPool.prefetch(world, terrain, x + dx, z + dz);
                    }
                }
            }
        }
        // в мир: чанки, у которых готовы и они, и соседи
        for (long[] o : order) {
            if (System.nanoTime() > deadline) {
                return;
            }
            int x = (int) (o[1] >> 32), z = (int) o[1];
            if (!readyAround(world, provider, x, z)) {
                continue;
            }
            List<Runnable> callbacks = m.remove(o[1]);
            provider.loadChunk(x, z);
            for (Runnable c : callbacks) {
                c.run();
            }
        }
    }

    /** Чанк и его 8 соседей загружены или готовы в пуле */
    private static boolean readyAround(WorldServer world, ChunkProviderServer provider, int x, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!provider.chunkExists(x + dx, z + dz) && TerrainPool.state(world, x + dx, z + dz) != 2
                    && !onDisk(provider, x + dx, z + dz)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Чанк уже сгенерирован и лежит на диске (его загрузка — чтение, не генерация) */
    private static boolean onDisk(ChunkProviderServer provider, int x, int z) {
        return provider.currentChunkLoader instanceof AnvilChunkLoader
            && ((AnvilChunkLoader) provider.currentChunkLoader).chunkExists(provider.worldObj, x, z);
    }

    /** Квадрат расстояния до ближайшего игрока измерения, в чанках */
    private static long distance(WorldServer world, int x, int z) {
        long best = Long.MAX_VALUE;
        for (Object o : world.playerEntities) {
            EntityPlayerMP p = (EntityPlayerMP) o;
            long dx = ((int) Math.floor(p.posX) >> 4) - x, dz = ((int) Math.floor(p.posZ) >> 4) - z;
            best = Math.min(best, dx * dx + dz * dz);
        }
        return best;
    }
}

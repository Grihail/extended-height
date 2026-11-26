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
 * Forge грузит чанки игрока через {@code ChunkProviderServer.loadChunk(x, z, callback)}: чанк с диска читается
 * асинхронно, а новый генерируется тут же, в главном потоке. При входе игрок ждёт все чанки обзора сразу (при обзоре 32
 * это 65×65), и сервер стоит, пока не сделает последний. Здесь новый чанк мира с параллельным генератором
 * ({@link IParallelTerrain}) ставится в пул потоков, а обратный вызов откладывается: каждый тик готовые колонки
 * вставляются в мир (ближние к игрокам первыми, во время, которое осталось от тика) и вызовы выполняются — игрок
 * получает чанк, как только он готов. Мир тот же: колонка та же, меняется только когда она вставлена.
 */
public final class PlayerChunkQueue {

    private static final long TICK_NANOS = 50_000_000L, MARGIN_NANOS = 5_000_000L;

    private static PlayerChunkQueue instance;

    /** Ждущие колонки по измерению: ключ колонки → обратные вызовы. Только главный поток */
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
     * Главный поток, {@code loadChunk(x, z, callback)} нового чанка (его нет ни в мире, ни на диске): взять его в
     * очередь. @return false — грузить как обычно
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
        TerrainPool.prefetch(world, (IParallelTerrain) generator, x, z);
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

    @SubscribeEvent
    public void onTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            tickStart = System.nanoTime();
            return;
        }
        long now = System.nanoTime();
        long deadline = now + Math.max(EhConfig.tickBudgetMs * 1_000_000L, TICK_NANOS - (now - tickStart) - MARGIN_NANOS);
        for (WorldServer world : MinecraftServer.getServer().worldServers) {
            Map<Long, List<Runnable>> m = pending.get(world);
            if (m == null || m.isEmpty()) {
                continue;
            }
            insertReady(world, m, deadline);
        }
    }

    /** Готовые колонки — в мир, ближние к игрокам первыми; вытесненные из пула — снова в пул */
    private static void insertReady(WorldServer world, Map<Long, List<Runnable>> m, long deadline) {
        ChunkProviderServer provider = world.theChunkProviderServer;
        IParallelTerrain terrain = (IParallelTerrain) provider.currentChunkProvider;
        List<long[]> ready = new ArrayList<>();
        for (Long k : m.keySet()) {
            int x = (int) (k >> 32), z = (int) (long) k;
            int state = TerrainPool.state(world, x, z);
            if (state == 2 || provider.chunkExists(x, z)) {
                ready.add(new long[] { distance(world, x, z), k });
            } else if (state == 0) {
                TerrainPool.prefetch(world, terrain, x, z);
            }
        }
        ready.sort((a, b) -> Long.compare(a[0], b[0]));
        for (long[] r : ready) {
            if (System.nanoTime() > deadline) {
                return;
            }
            int x = (int) (r[1] >> 32), z = (int) r[1];
            List<Runnable> callbacks = m.remove(r[1]);
            // колонка готова: loadChunk возьмёт её из пула, populate и свет — как у любого чанка
            provider.loadChunk(x, z);
            for (Runnable c : callbacks) {
                c.run();
            }
        }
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

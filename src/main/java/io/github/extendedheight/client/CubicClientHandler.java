package io.github.extendedheight.client;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.init.Blocks;
import net.minecraft.network.INetHandler;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.MathHelper;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.World;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.core.CubicTable;
import io.github.extendedheight.core.IClientCubicTable;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.MixinPlugin;
import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.core.YBounds;
import io.github.extendedheight.core.cubic.ClientCubicWorld;
import io.github.extendedheight.core.cubic.CubeRenderTracker;
import io.github.extendedheight.core.cubic.CubicColumn;
import io.github.extendedheight.core.cubic.CubicHooks;
import io.github.extendedheight.mixins.early.client.WorldClientAccessor;
import io.github.extendedheight.net.CPacketCubeAck;
import io.github.extendedheight.net.CubicPackets;
import io.github.extendedheight.net.ExtPackets;
import io.github.extendedheight.net.SPacketColumnUnload;
import io.github.extendedheight.net.SPacketCubeBlocks;
import io.github.extendedheight.net.SPacketCubeUnload;
import io.github.extendedheight.net.SPacketCubes;
import io.github.extendedheight.net.SPacketCubicColumn;
import io.github.extendedheight.net.SPacketCubicWorlds;

/** C5: клиент кубического мира — создание мира, пакеты колонок и кубов (главный поток, по порядку с ванильными) */
public final class CubicClientHandler {

    /** Запасной отказ: эта версия Angelica не приняла миксины кубического мира; текст для экрана отключения */
    public static final String ANGELICA_REFUSAL = "ExtendedHeight: this world is a cubic world (infinite height, "
        + "experimental), and this Angelica version is not supported in cubic worlds - update ExtendedHeight or "
        + "use a tested Angelica version (2.2.44).";

    private static volatile boolean refusePending;
    /** Текст отложенного отказа */
    private static volatile String refuseText = ANGELICA_REFUSAL;
    private static int warnings;

    private CubicClientHandler() {}

    /** Клиентская часть: признак кубического мира для замены C07/C08 и сторож запасного отказа с Angelica */
    public static void init() {
        ExtPackets.clientCubic = () -> YBounds.isCubic(Minecraft.getMinecraft().theWorld);
        FMLCommonHandler.instance()
            .bus()
            .register(new Ticker());
    }

    /** Отказ — на следующем тике клиента, когда мир уже создан (иначе следующие пакеты упали бы без мира) */
    public static final class Ticker {

        @SubscribeEvent
        public void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END || !refusePending) {
                return;
            }
            refusePending = false;
            NetHandlerPlayClient h = Minecraft.getMinecraft()
                .getNetHandler();
            String text = refuseText;
            ExtendedHeightMod.LOG.error(text);
            if (h != null && h.getNetworkManager() != null) {
                h.getNetworkManager()
                    .closeChannel(new ChatComponentText(text));
            }
        }
    }

    /** Кубический мир клиента: текущий или null */
    public static ClientCubicWorld cubic() {
        WorldClient w = Minecraft.getMinecraft().theWorld;
        Object c = w == null ? null : ((ICubicWorld) w).eh$cubic();
        return c instanceof ClientCubicWorld ? (ClientCubicWorld) c : null;
    }

    public static void handleWorlds(INetHandler handler, SPacketCubicWorlds p) {
        CubicPackets.RECEIVED.incrementAndGet(CubicPackets.WORLDS);
        if (handler instanceof IClientCubicTable) {
            ((IClientCubicTable) handler).eh$setCubicTable(p.table(), p.vertical);
        }
    }

    /** Создание клиентского мира (finishSetup до провайдера чанков): кубический ли он по таблице сервера */
    public static void setupWorld(World world) {
        if (!(world instanceof WorldClient)) {
            return;
        }
        NetHandlerPlayClient handler = ((WorldClientAccessor) world).eh$getSendQueue();
        if (!(handler instanceof IClientCubicTable)) {
            return;
        }
        IClientCubicTable t = (IClientCubicTable) handler;
        Integer log2 = t.eh$getCubicTable()
            .get(world.provider.dimensionId);
        if (log2 == null) {
            return;
        }
        Object cw = CubicHooks.createClientWorld(world, log2, t.eh$getCubicVertical());
        ((ICubicWorld) world).eh$setCubic(cw, CubicTable.minY(log2), CubicTable.maxYExcl(log2));
        ExtendedHeightMod.LOG.info(
            "Client world of dimension {} is cubic (Y limit ±2^{}, server vertical distance {})",
            world.provider.dimensionId,
            log2,
            t.eh$getCubicVertical());
        // C7: несовместимые моды клиента — отключение с текстом на следующем тике
        String refusal = io.github.extendedheight.core.cubic.CubicCompat.refusal();
        if (refusal != null) {
            refuseText = refusal;
            refusePending = true;
            return;
        }
        if (MixinPlugin.angelicaPresent()) {
            attachAngelica((ClientCubicWorld) cw);
        }
    }

    /** Angelica: кубы — секции её рендера; если миксины не встали в эту версию Angelica — запасной отказ */
    private static void attachAngelica(ClientCubicWorld cw) {
        ClassLoader loader = CubicClientHandler.class.getClassLoader();
        for (String name : MixinPlugin.ANGELICA_CUBIC_TARGETS) {
            try {
                // Загрузка класса применяет миксины, и проверка видит все обработчики
                Class.forName(name, false, loader);
            } catch (ClassNotFoundException | LinkageError e) {
                ExtendedHeightMod.LOG.warn("Angelica class {} could not be loaded: {}", name, e.toString());
            }
        }
        List<String> missing = MixinPlugin.angelicaCubicMissing();
        if (!missing.isEmpty()) {
            ExtendedHeightMod.LOG.error("Angelica integration for cubic worlds is not applied: {}", missing);
            refuseText = ANGELICA_REFUSAL;
            refusePending = true;
            return;
        }
        cw.renderTracker = new CubeRenderTracker(cw);
        ExtendedHeightMod.LOG.info("Cubic world is rendered by Angelica: render sections are client cubes");
    }

    private static boolean ready(ClientCubicWorld cw, String what) {
        if (cw != null) {
            return true;
        }
        if (warnings++ < 5) {
            ExtendedHeightMod.LOG.warn("{} received, but the client world is not cubic; ignored", what);
        }
        return false;
    }

    /** Пересборка куба и 6 соседей по граням (не 26: рёбра и углы куба соседям не нужны) */
    private static void markCube(World w, int cx, int cy, int cz) {
        int x = cx << 4, y = cy << 4, z = cz << 4;
        // Ваниль расширяет диапазон на блок: внутренний диапазон — ровно этот куб
        w.markBlockRangeForRenderUpdate(x + 1, y + 1, z + 1, x + 14, y + 14, z + 14);
        // Тонкий слой у грани задевает этот куб и одного соседа
        w.markBlockRangeForRenderUpdate(x - 1, y + 1, z + 1, x - 1, y + 14, z + 14);
        w.markBlockRangeForRenderUpdate(x + 16, y + 1, z + 1, x + 16, y + 14, z + 14);
        w.markBlockRangeForRenderUpdate(x + 1, y - 1, z + 1, x + 14, y - 1, z + 14);
        w.markBlockRangeForRenderUpdate(x + 1, y + 16, z + 1, x + 14, y + 16, z + 14);
        w.markBlockRangeForRenderUpdate(x + 1, y + 1, z - 1, x + 14, y + 14, z - 1);
        w.markBlockRangeForRenderUpdate(x + 1, y + 1, z + 16, x + 14, y + 14, z + 16);
    }

    /** Колонка целиком в пределах окна рендера вокруг камеры */
    private static void markColumnWindow(World w, int cx, int cz, int loCy, int hiCy) {
        EntityLivingBase view = Minecraft.getMinecraft().renderViewEntity;
        if (view != null) {
            int ccy = MathHelper.floor_double(view.posY) >> 4;
            loCy = Math.max(loCy, ccy - 18);
            hiCy = Math.min(hiCy, ccy + 18);
        }
        if (loCy > hiCy) {
            return;
        }
        w.markBlockRangeForRenderUpdate(cx << 4, loCy << 4, cz << 4, (cx << 4) + 15, (hiCy << 4) + 15, (cz << 4) + 15);
    }

    public static void handleColumn(SPacketCubicColumn p) {
        CubicPackets.RECEIVED.incrementAndGet(CubicPackets.COLUMN);
        ClientCubicWorld cw = cubic();
        if (!ready(cw, "Cubic column")) {
            return;
        }
        WorldClient world = (WorldClient) cw.world;
        CubicColumn col = cw.peekColumn(p.cx, p.cz);
        if (col == null) {
            world.doPreChunk(p.cx, p.cz, true);
            col = cw.peekColumn(p.cx, p.cz);
            cw.columnsReceived++;
            if (col == null) {
                return;
            }
        }
        if (p.biomes != null) {
            SectionBlocks.setBiomes(col.chunk, p.biomes);
        }
        int[] old = cw.setTops(col, p.tops);
        if (old != null) {
            // Сменился верх неба: свет кубов без хранилища между старым и новым верхом
            int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
            for (int i = 0; i < 256; i++) {
                if (old[i] != p.tops[i]) {
                    int a = old[i] == Integer.MIN_VALUE ? cw.minCubeY : old[i];
                    int b = p.tops[i] == Integer.MIN_VALUE ? cw.minCubeY : p.tops[i];
                    lo = Math.min(lo, Math.min(a, b));
                    hi = Math.max(hi, Math.max(a, b) + 1);
                }
            }
            if (lo <= hi) {
                markColumnWindow(world, p.cx, p.cz, lo, hi);
            }
        }
    }

    public static void handleCubes(SPacketCubes p) {
        CubicPackets.RECEIVED.incrementAndGet(CubicPackets.CUBES);
        ClientCubicWorld cw = cubic();
        if (!ready(cw, "Cubes")) {
            return;
        }
        WorldClient world = (WorldClient) cw.world;
        cw.bytesReceived += p.raw.length;
        ByteBuffer bb = ByteBuffer.wrap(p.raw);
        for (int k = 0; k < p.count; k++) {
            int cx = bb.getInt(), cy = bb.getInt(), cz = bb.getInt();
            int flags = bb.get();
            ExtendedBlockStorage ebs = null;
            if ((flags & SPacketCubes.STORAGE) != 0) {
                boolean sky = (flags & SPacketCubes.SKY) != 0;
                ebs = new ExtendedBlockStorage(cy << 4, sky);
                bb.get(SectionBlocks.lsb(ebs));
                bb.get(SectionBlocks.meta(ebs).data);
                bb.get(ebs.getBlocklightArray().data);
                if (sky) {
                    bb.get(ebs.getSkylightArray().data);
                }
                if ((flags & SPacketCubes.ADD) != 0) {
                    bb.get(SectionBlocks.createMsb(ebs).data);
                }
                readWide(bb, flags, ebs);
                ebs.removeInvalidBlocks();
            }
            if (!cw.isValidCubeY(cy)) {
                continue;
            }
            CubicColumn col = cw.peekColumn(cx, cz);
            if (col == null) {
                world.doPreChunk(cx, cz, true);
                col = cw.peekColumn(cx, cz);
                if (col == null) {
                    continue;
                }
            }
            List<Object[]> tiles = tilesOf(col, cy);
            boolean replaced = col.get(cy) != null;
            cw.putCube(col, cy, ebs);
            refreshTiles(col, tiles);
            if (cw.renderTracker != null) {
                createTiles(col, cy, ebs);
            }
            if (replaced) {
                // Куб заменён (пересвет, много правок): соседи могли видеть его старые блоки и свет
                markCube(world, cx, cy, cz);
            } else {
                // C6: первый приход — дальние соседи не пересобираются (на месте куба у них был «воздух»)
                CubeRebuild.onArrived(world, cw, cx, cy, cz);
            }
        }
    }

    /** Старшие части id и метаданных; без EndlessIDs у клиента пропускаются */
    private static void readWide(ByteBuffer bb, int flags, ExtendedBlockStorage ebs) {
        if (flags < SPacketCubes.WIDE) {
            return;
        }
        byte[][] parts = new byte[SectionBlocks.WIDE_PARTS][];
        for (int k = 0; k < parts.length; k++) {
            if ((flags & SPacketCubes.WIDE << k) != 0) {
                parts[k] = new byte[SectionBlocks.widePartLength(k)];
                bb.get(parts[k]);
            }
        }
        if (SectionBlocks.extendedIds()) {
            SectionBlocks.setWideParts(ebs, parts);
        }
    }

    /** C7: подтверждение серверу — пакет кубов обработан */
    public static void ackCubes(int bytes) {
        NetHandlerPlayClient h = Minecraft.getMinecraft()
            .getNetHandler();
        if (h != null) {
            h.addToSendQueue(new CPacketCubeAck(bytes));
        }
    }

    /** Тайлы куба со старыми блоком и meta (как ClientChunkFill до замены данных) */
    private static List<Object[]> tilesOf(CubicColumn col, int cy) {
        Map<?, ?> map = col.chunk.chunkTileEntityMap;
        if (map.isEmpty()) {
            return null;
        }
        List<Object[]> out = null;
        for (Object o : map.values()) {
            TileEntity te = (TileEntity) o;
            if (te.yCoord >> 4 != cy) {
                continue;
            }
            te.updateContainingBlockInfo();
            int meta = te.getBlockMetadata();
            Block block = te.getBlockType();
            if (out == null) {
                out = new ArrayList<>();
            }
            out.add(new Object[] { te, block, meta });
        }
        return out;
    }

    /** Angelica: тайлы блоков куба создаются сразу (её сборщик не создаёт их лениво, как ванильный ChunkCache) */
    private static void createTiles(CubicColumn col, int cy, ExtendedBlockStorage ebs) {
        if (ebs == null || ebs.isEmpty()) {
            return;
        }
        int baseY = cy << 4;
        for (int i = 0; i < 4096; i++) {
            int x = i & 15, z = i >> 4 & 15, y = i >> 8;
            Block block = ebs.getBlockByExtId(x, y, z);
            if (block == Blocks.air || !block.hasTileEntity(ebs.getExtBlockMetadata(x, y, z))) {
                continue;
            }
            ChunkPosition pos = new ChunkPosition(x, baseY + y, z);
            TileEntity te = (TileEntity) col.chunk.chunkTileEntityMap.get(pos);
            if (te != null && te.isInvalid()) {
                col.chunk.chunkTileEntityMap.remove(pos);
                te = null;
            }
            if (te == null) {
                col.chunk.func_150806_e(x, baseY + y, z); // создаёт тайл, как ленивый поиск ванильного рендера
            }
        }
    }

    /** Тайлы, чей блок сменился, — недействительны (ваниль: Chunk.fillChunk) */
    private static void refreshTiles(CubicColumn col, List<Object[]> tiles) {
        if (tiles == null) {
            return;
        }
        for (Object[] t : tiles) {
            TileEntity te = (TileEntity) t[0];
            Block block = (Block) t[1];
            int meta = (Integer) t[2];
            int x = te.xCoord & 15, y = te.yCoord, z = te.zCoord & 15;
            Block now = col.chunk.getBlock(x, y, z);
            int nowMeta = col.chunk.getBlockMetadata(x, y, z);
            if ((block != now || meta != nowMeta)
                && te.shouldRefresh(block, now, meta, nowMeta, col.chunk.worldObj, te.xCoord, y, te.zCoord)) {
                te.invalidate();
                col.chunk.chunkTileEntityMap.remove(new ChunkPosition(x, y, z));
            } else {
                te.updateContainingBlockInfo();
            }
        }
    }

    public static void handleCubeUnload(SPacketCubeUnload p) {
        CubicPackets.RECEIVED.incrementAndGet(CubicPackets.CUBE_UNLOAD);
        ClientCubicWorld cw = cubic();
        if (!ready(cw, "Cube unload")) {
            return;
        }
        World world = cw.world;
        for (int i = 0; i + 2 < p.coords.length; i += 3) {
            int cx = p.coords[i], cy = p.coords[i + 1], cz = p.coords[i + 2];
            CubicColumn col = cw.peekColumn(cx, cz);
            if (col == null || !cw.removeCube(col, cy)) {
                continue;
            }
            Iterator<?> it = col.chunk.chunkTileEntityMap.values()
                .iterator();
            while (it.hasNext()) {
                TileEntity te = (TileEntity) it.next();
                if (te.yCoord >> 4 == cy) {
                    world.func_147457_a(te);
                    it.remove();
                }
            }
            markCube(world, cx, cy, cz);
        }
    }

    public static void handleColumnUnload(SPacketColumnUnload p) {
        CubicPackets.RECEIVED.incrementAndGet(CubicPackets.COLUMN_UNLOAD);
        ClientCubicWorld cw = cubic();
        if (!ready(cw, "Column unload")) {
            return;
        }
        if (cw.peekColumn(p.cx, p.cz) == null) {
            return;
        }
        WorldClient world = (WorldClient) cw.world;
        world.doPreChunk(p.cx, p.cz, false);
        cw.columnsUnloaded++;
        markColumnWindow(world, p.cx, p.cz, cw.minCubeY, cw.maxCubeYExcl - 1);
    }

    public static void handleCubeBlocks(SPacketCubeBlocks p) {
        CubicPackets.RECEIVED.incrementAndGet(CubicPackets.CUBE_BLOCKS);
        ClientCubicWorld cw = cubic();
        if (!ready(cw, "Cube block changes")) {
            return;
        }
        if (cw.peekCube(p.cx, p.cy, p.cz) == null) {
            return;
        }
        WorldClient world = (WorldClient) cw.world;
        for (int i = 0; i < p.positions.length; i++) {
            int pos = p.positions[i];
            int x = (p.cx << 4) + (pos & 15), y = (p.cy << 4) + (pos >> 8 & 15), z = (p.cz << 4) + (pos >> 4 & 15);
            world.func_147492_c(x, y, z, p.blocks[i], p.metas[i]);
            cw.blockChanges++;
        }
    }
}

package io.github.extendedheight.net;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import net.minecraft.network.INetHandler;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.common.DimensionManager;

import io.github.extendedheight.client.CubicClientHandler;
import io.github.extendedheight.core.CubicTable;
import io.github.extendedheight.core.EhConfig;
import io.github.extendedheight.core.ICubicTableHolder;
import io.github.extendedheight.core.RangeResolver;

/** 0x67 (C5): кубические измерения сервера (предел Y) и вертикальная дальность; перед S01 и S07 */
public class SPacketCubicWorlds extends Packet implements ExtPackets.IExtPacket {

    /** Измерение → степень предела Y */
    private Map<Integer, Integer> table = Collections.emptyMap();
    /** Вертикальная дальность сервера в кубах (уже с учётом горизонтальной) */
    public int vertical;

    public SPacketCubicWorlds() {}

    public SPacketCubicWorlds(Map<Integer, Integer> table, int vertical) {
        this.table = Collections.unmodifiableMap(new LinkedHashMap<>(table));
        this.vertical = vertical;
    }

    /** Таблица сервера или null, если кубических измерений нет */
    public static SPacketCubicWorlds forServer() {
        World overworld = DimensionManager.getWorld(0);
        if (overworld == null) {
            return null;
        }
        WorldInfo root = RangeResolver.rootInfo(overworld.getWorldInfo());
        CubicTable cubic = ((ICubicTableHolder) root).eh$getCubicTable();
        if (cubic.isEmpty()) {
            return null;
        }
        Map<Integer, Integer> t = new LinkedHashMap<>();
        for (CubicTable.Entry e : cubic.entries()
            .values()) {
            t.put(e.dim, e.yLimitLog2);
        }
        MinecraftServer server = MinecraftServer.getServer();
        int h = server == null ? 8
            : server.getConfigurationManager()
                .getViewDistance();
        CubicPackets.SENT.incrementAndGet(CubicPackets.WORLDS);
        return new SPacketCubicWorlds(t, EhConfig.cubicVertical(h));
    }

    public Map<Integer, Integer> table() {
        return table;
    }

    @Override
    public void readPacketData(PacketBuffer buf) throws IOException {
        int n = buf.readVarIntFromBuffer();
        if (n < 0 || n > 4096) {
            throw new IOException("Bad cubic world table size " + n);
        }
        Map<Integer, Integer> t = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int dim = buf.readInt();
            int log2 = buf.readUnsignedByte();
            String error = CubicTable.validate(CubicTable.FORMAT, log2);
            if (error != null) {
                throw new IOException("Bad cubic entry for dimension " + dim + ": " + error);
            }
            t.put(dim, log2);
        }
        table = Collections.unmodifiableMap(t);
        vertical = buf.readUnsignedByte();
    }

    @Override
    public void writePacketData(PacketBuffer buf) throws IOException {
        buf.writeVarIntToBuffer(table.size());
        for (Map.Entry<Integer, Integer> e : table.entrySet()) {
            buf.writeInt(e.getKey());
            buf.writeByte(e.getValue());
        }
        buf.writeByte(vertical);
    }

    @Override
    public void processPacket(INetHandler handler) {
        CubicClientHandler.handleWorlds(handler, this);
    }

    @Override
    public String serialize() {
        return "cubic=" + table + ", vertical=" + vertical;
    }
}

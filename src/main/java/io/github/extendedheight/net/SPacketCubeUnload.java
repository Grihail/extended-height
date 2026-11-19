package io.github.extendedheight.net;

import java.io.IOException;
import java.util.Arrays;

import net.minecraft.network.INetHandler;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;

import io.github.extendedheight.client.CubicClientHandler;

/** 0x6A (C5): кубы, которые клиент должен забыть (x, y, z подряд) */
public class SPacketCubeUnload extends Packet implements ExtPackets.IExtPacket {

    public static final int MAX_CUBES = 65536;

    public int[] coords;

    public SPacketCubeUnload() {}

    public SPacketCubeUnload(int[] coords, int count) {
        this.coords = Arrays.copyOf(coords, count * 3);
        CubicPackets.SENT.incrementAndGet(CubicPackets.CUBE_UNLOAD);
    }

    @Override
    public void readPacketData(PacketBuffer buf) throws IOException {
        int n = buf.readVarIntFromBuffer();
        if (n < 0 || n > MAX_CUBES) {
            throw new IOException("Bad cube unload size " + n);
        }
        coords = new int[n * 3];
        for (int i = 0; i < coords.length; i++) {
            coords[i] = buf.readInt();
        }
    }

    @Override
    public void writePacketData(PacketBuffer buf) throws IOException {
        buf.writeVarIntToBuffer(coords.length / 3);
        for (int v : coords) {
            buf.writeInt(v);
        }
    }

    @Override
    public void processPacket(INetHandler handler) {
        CubicClientHandler.handleCubeUnload(this);
    }

    @Override
    public String serialize() {
        return "cubes=" + coords.length / 3;
    }
}

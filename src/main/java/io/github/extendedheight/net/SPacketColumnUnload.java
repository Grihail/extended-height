package io.github.extendedheight.net;

import java.io.IOException;

import net.minecraft.network.INetHandler;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;

import io.github.extendedheight.client.CubicClientHandler;

/** 0x6B (C5): явная выгрузка колонки со всеми её кубами (не «пустая маска» S21) */
public class SPacketColumnUnload extends Packet implements ExtPackets.IExtPacket {

    public int cx, cz;

    public SPacketColumnUnload() {}

    public SPacketColumnUnload(int cx, int cz) {
        this.cx = cx;
        this.cz = cz;
        CubicPackets.SENT.incrementAndGet(CubicPackets.COLUMN_UNLOAD);
    }

    @Override
    public void readPacketData(PacketBuffer buf) throws IOException {
        cx = buf.readInt();
        cz = buf.readInt();
    }

    @Override
    public void writePacketData(PacketBuffer buf) throws IOException {
        buf.writeInt(cx);
        buf.writeInt(cz);
    }

    @Override
    public void processPacket(INetHandler handler) {
        CubicClientHandler.handleColumnUnload(this);
    }

    @Override
    public String serialize() {
        return "x=" + cx + ", z=" + cz;
    }
}

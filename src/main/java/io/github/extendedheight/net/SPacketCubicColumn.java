package io.github.extendedheight.net;

import java.io.IOException;

import net.minecraft.network.INetHandler;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;

import io.github.extendedheight.client.CubicClientHandler;
import io.github.extendedheight.core.SectionBlocks;

/** 0x68 (C5): колонка — биомы (при первой отправке) и верх неба по столбикам в кубах; создаёт колонку у клиента */
public class SPacketCubicColumn extends Packet implements ExtPackets.IExtPacket {

    public int cx, cz;
    /** null — только верх неба (колонка уже у клиента) */
    public short[] biomes;
    /** 256 номеров куба; Integer.MIN_VALUE — в столбике нет непрозрачного */
    public int[] tops;

    public SPacketCubicColumn() {}

    public SPacketCubicColumn(int cx, int cz, short[] biomes, int[] tops) {
        this.cx = cx;
        this.cz = cz;
        this.biomes = biomes == null ? null : biomes.clone();
        this.tops = tops.clone();
        CubicPackets.SENT.incrementAndGet(CubicPackets.COLUMN);
    }

    @Override
    public void readPacketData(PacketBuffer buf) throws IOException {
        cx = buf.readInt();
        cz = buf.readInt();
        if (buf.readBoolean()) {
            byte[] low = new byte[256], high = null;
            buf.readBytes(low);
            if (buf.readBoolean()) {
                high = new byte[256];
                buf.readBytes(high);
            }
            biomes = SectionBlocks.biomesOf(low, high);
        }
        tops = new int[256];
        for (int i = 0; i < 256; i++) {
            tops[i] = buf.readInt();
        }
    }

    @Override
    public void writePacketData(PacketBuffer buf) throws IOException {
        buf.writeInt(cx);
        buf.writeInt(cz);
        buf.writeBoolean(biomes != null);
        if (biomes != null) {
            buf.writeBytes(SectionBlocks.biomeLow(biomes));
            byte[] high = SectionBlocks.biomeHigh(biomes);
            buf.writeBoolean(high != null);
            if (high != null) {
                buf.writeBytes(high);
            }
        }
        for (int i = 0; i < 256; i++) {
            buf.writeInt(tops[i]);
        }
    }

    @Override
    public void processPacket(INetHandler handler) {
        CubicClientHandler.handleColumn(this);
    }

    @Override
    public String serialize() {
        return "x=" + cx + ", z=" + cz + ", biomes=" + (biomes != null);
    }
}

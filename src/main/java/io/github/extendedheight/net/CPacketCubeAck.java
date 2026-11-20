package io.github.extendedheight.net;

import java.io.IOException;

import net.minecraft.network.INetHandler;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** 0x62 (C7): клиент обработал пакет кубов на столько байт — сервер шлёт дальше, а не копит */
public class CPacketCubeAck extends Packet implements ExtPackets.IExtPacket {

    public int bytes;

    public CPacketCubeAck() {}

    public CPacketCubeAck(int bytes) {
        this.bytes = bytes;
    }

    @Override
    public void readPacketData(PacketBuffer buf) throws IOException {
        bytes = buf.readVarIntFromBuffer();
    }

    @Override
    public void writePacketData(PacketBuffer buf) throws IOException {
        buf.writeVarIntToBuffer(bytes);
    }

    @Override
    public void processPacket(INetHandler handler) {
        if (!(handler instanceof NetHandlerPlayServer)) {
            return;
        }
        NetHandlerPlayServer h = (NetHandlerPlayServer) handler;
        if (h.playerEntity == null || h.playerEntity.worldObj == null) {
            return;
        }
        Object cw = ((ICubicWorld) h.playerEntity.worldObj).eh$cubic();
        CubicHooks.ackCubes(cw, h.playerEntity, bytes);
    }

    @Override
    public String serialize() {
        return "bytes=" + bytes;
    }
}

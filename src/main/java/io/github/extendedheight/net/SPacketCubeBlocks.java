package io.github.extendedheight.net;

import java.io.IOException;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.network.INetHandler;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.client.CubicClientHandler;

/** 0x6D (C5): изменения блоков одного куба — до 64 (позиция y << 8 | z << 4 | x, блок, meta) */
public class SPacketCubeBlocks extends Packet implements ExtPackets.IExtPacket {

    public static final int MAX_CHANGES = 64;

    public int cx, cy, cz;
    public short[] positions;
    public Block[] blocks;
    public byte[] metas;

    public SPacketCubeBlocks() {}

    /** Блоки и meta читаются из хранилища куба сейчас (null — воздух) */
    public SPacketCubeBlocks(int cx, int cy, int cz, short[] pos, int n, ExtendedBlockStorage ebs) {
        this.cx = cx;
        this.cy = cy;
        this.cz = cz;
        positions = new short[n];
        blocks = new Block[n];
        metas = new byte[n];
        for (int i = 0; i < n; i++) {
            int p = pos[i] & 0xFFF;
            positions[i] = (short) p;
            int x = p & 15, z = p >> 4 & 15, y = p >> 8;
            blocks[i] = ebs == null ? Blocks.air : ebs.getBlockByExtId(x, y, z);
            metas[i] = (byte) (ebs == null ? 0 : ebs.getExtBlockMetadata(x, y, z));
        }
        CubicPackets.SENT.incrementAndGet(CubicPackets.CUBE_BLOCKS);
    }

    @Override
    public void readPacketData(PacketBuffer buf) throws IOException {
        cx = buf.readInt();
        cy = buf.readInt();
        cz = buf.readInt();
        int n = buf.readVarIntFromBuffer();
        if (n < 0 || n > MAX_CHANGES) {
            throw new IOException("Bad cube block change size " + n);
        }
        positions = new short[n];
        blocks = new Block[n];
        metas = new byte[n];
        for (int i = 0; i < n; i++) {
            positions[i] = (short) (buf.readShort() & 0xFFF);
            blocks[i] = Block.getBlockById(buf.readVarIntFromBuffer());
            metas[i] = (byte) (buf.readUnsignedByte() & 15);
        }
    }

    @Override
    public void writePacketData(PacketBuffer buf) throws IOException {
        buf.writeInt(cx);
        buf.writeInt(cy);
        buf.writeInt(cz);
        buf.writeVarIntToBuffer(positions.length);
        for (int i = 0; i < positions.length; i++) {
            buf.writeShort(positions[i]);
            buf.writeVarIntToBuffer(Block.getIdFromBlock(blocks[i]));
            buf.writeByte(metas[i]);
        }
    }

    @Override
    public void processPacket(INetHandler handler) {
        CubicClientHandler.handleCubeBlocks(this);
    }

    @Override
    public String serialize() {
        return String.format("cube=%d,%d,%d, count=%d", cx, cy, cz, positions.length);
    }
}

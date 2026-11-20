package io.github.extendedheight.net;

import java.io.IOException;
import java.util.Arrays;

import net.minecraft.network.INetHandler;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.client.CubicClientHandler;

/** 0x69 (C5): кубы подряд, массивы в порядке S21; deflate только при записи в сеть */
public class SPacketCubes extends Packet implements ExtPackets.IExtPacket {

    /** Флаги куба: есть хранилище, есть Add, есть свет неба */
    public static final int STORAGE = 1, ADD = 2, SKY = 4;
    /** Заголовок куба: 3 int и байт флагов */
    public static final int HEADER = 13;
    /** Больше кубов в пакете не кладём: худший случай с Add — ~1,6 МиБ, кадр не больше 2 МиБ */
    public static final int MAX_CUBES = 128;
    public static final int MAX_CUBE_BYTES = HEADER + 4096 + 4 * 2048;

    public int count;
    /** Несжатые данные */
    public byte[] raw;
    private byte[] compressed;

    public SPacketCubes() {}

    private SPacketCubes(int count, byte[] raw) {
        this.count = count;
        this.raw = raw;
        CubicPackets.SENT.incrementAndGet(CubicPackets.CUBES);
    }

    /** Байт куба в пакете */
    public static int cubeBytes(ExtendedBlockStorage ebs) {
        if (ebs == null) {
            return HEADER;
        }
        int n = HEADER + 4096 + 2048 + 2048;
        if (ebs.getSkylightArray() != null) {
            n += 2048;
        }
        if (ebs.getBlockMSBArray() != null) {
            n += 2048;
        }
        return n;
    }

    /** Сборка пакета на сервере: кубы копируются в один буфер */
    public static final class Builder {

        private byte[] buf = new byte[16384];
        private int len;
        private int count;

        public int count() {
            return count;
        }

        public int bytes() {
            return len;
        }

        public boolean isFull() {
            return count >= MAX_CUBES;
        }

        public void add(int cx, int cy, int cz, ExtendedBlockStorage ebs) {
            int need = cubeBytes(ebs);
            if (len + need > buf.length) {
                buf = Arrays.copyOf(buf, Math.max(buf.length * 2, len + need));
            }
            len = putInt(cx, len);
            len = putInt(cy, len);
            len = putInt(cz, len);
            int flags = 0;
            if (ebs != null) {
                flags |= STORAGE;
                if (ebs.getBlockMSBArray() != null) {
                    flags |= ADD;
                }
                if (ebs.getSkylightArray() != null) {
                    flags |= SKY;
                }
            }
            buf[len++] = (byte) flags;
            if (ebs != null) {
                len = put(ebs.getBlockLSBArray(), len);
                len = put(ebs.getMetadataArray(), len);
                len = put(ebs.getBlocklightArray(), len);
                if ((flags & SKY) != 0) {
                    len = put(ebs.getSkylightArray(), len);
                }
                if ((flags & ADD) != 0) {
                    len = put(ebs.getBlockMSBArray(), len);
                }
            }
            count++;
        }

        private int putInt(int v, int p) {
            buf[p] = (byte) (v >>> 24);
            buf[p + 1] = (byte) (v >>> 16);
            buf[p + 2] = (byte) (v >>> 8);
            buf[p + 3] = (byte) v;
            return p + 4;
        }

        private int put(byte[] a, int p) {
            System.arraycopy(a, 0, buf, p, a.length);
            return p + a.length;
        }

        private int put(NibbleArray a, int p) {
            return put(a.data, p);
        }

        /** Пакет и сброс построителя; null — пусто */
        public SPacketCubes build() {
            if (count == 0) {
                return null;
            }
            SPacketCubes p = new SPacketCubes(count, Arrays.copyOf(buf, len));
            len = 0;
            count = 0;
            return p;
        }
    }

    /** Один пакет могут писать для разных игроков из разных сетевых потоков */
    private synchronized byte[] compressed() {
        if (compressed == null) {
            compressed = ChunkCodec.deflate(raw);
        }
        return compressed;
    }

    @Override
    public void readPacketData(PacketBuffer buf) throws IOException {
        count = buf.readVarIntFromBuffer();
        int rawLength = buf.readInt();
        int compressedLength = buf.readInt();
        if (count < 0 || count > MAX_CUBES
            || rawLength < 0
            || rawLength > count * MAX_CUBE_BYTES
            || compressedLength < 0
            || compressedLength > buf.readableBytes()) {
            throw new IOException("Bad cubes packet: " + count + " cubes, " + rawLength + "/" + compressedLength);
        }
        byte[] c = new byte[compressedLength];
        buf.readBytes(c);
        raw = ChunkCodec.inflate(c, rawLength);
    }

    @Override
    public void writePacketData(PacketBuffer buf) throws IOException {
        byte[] c = compressed();
        buf.writeVarIntToBuffer(count);
        buf.writeInt(raw.length);
        buf.writeInt(c.length);
        buf.writeBytes(c);
    }

    @Override
    public void processPacket(INetHandler handler) {
        try {
            CubicClientHandler.handleCubes(this);
        } finally {
            // C7: подтверждение и для отброшенного пакета: иначе сервер ждал бы вечно
            CubicClientHandler.ackCubes(raw == null ? 0 : raw.length);
        }
    }

    @Override
    public String serialize() {
        return "cubes=" + count + ", bytes=" + (raw == null ? 0 : raw.length);
    }
}

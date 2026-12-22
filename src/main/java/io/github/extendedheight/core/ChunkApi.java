package io.github.extendedheight.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import com.falsepattern.chunk.internal.DataRegistryImpl;

import io.github.extendedheight.net.SectionMask;

/** Секции расширенных миров через ChunkAPI: в сети и на диске остаются данные других модов (EndlessIDs) */
public final class ChunkApi {

    private static final String REGISTRY = "com.falsepattern.chunk.internal.DataRegistryImpl";
    private static final boolean ACTIVE = detect();
    private static final int BIOME_BYTES = 512;

    private static final ThreadLocal<byte[]> SCRATCH = ThreadLocal.withInitial(() -> new byte[0]);

    private ChunkApi() {}

    /** ChunkAPI стоит и умеет данные отдельной секции */
    public static boolean active() {
        return ACTIVE;
    }

    private static boolean detect() {
        if (ChunkApi.class.getResource("/" + REGISTRY.replace('.', '/') + ".class") == null) {
            return false;
        }
        try {
            Class<?> c = Class.forName(REGISTRY);
            c.getMethod("maxPacketSizeCubic");
            c.getMethod("writeToBufferCubic", Chunk.class, ExtendedBlockStorage.class, byte[].class);
            c.getMethod("readFromBufferCubic", Chunk.class, ExtendedBlockStorage.class, byte[].class);
            c.getMethod("readSubChunkFromNBT", Chunk.class, ExtendedBlockStorage.class, NBTTagCompound.class);
            c.getMethod("readChunkFromNBT", Chunk.class, NBTTagCompound.class);
            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            io.github.extendedheight.ExtendedHeightMod.LOG
                .error("This version of ChunkAPI has no per-section data; its data is not kept in tall worlds", e);
            return false;
        }
    }

    // ---- диск ----

    public static void readSection(Chunk chunk, ExtendedBlockStorage ebs, NBTTagCompound section) {
        DataRegistryImpl.readSubChunkFromNBT(chunk, ebs, section);
    }

    public static void readChunk(Chunk chunk, NBTTagCompound level) {
        DataRegistryImpl.readChunkFromNBT(chunk, level);
    }

    // ---- сеть: int длина чанка с собой, секции маски (int длина, данные), биомы полного чанка ----

    public static byte[] write(Chunk chunk, SectionMask mask, boolean full) {
        byte[] scratch = SCRATCH.get();
        int max = DataRegistryImpl.maxPacketSizeCubic();
        if (scratch.length < max) {
            SCRATCH.set(scratch = new byte[max]);
        }
        ExtendedBlockStorage[] s = chunk.getBlockStorageArray();
        byte[] out = new byte[4 + mask.bitCount() * 12800 + BIOME_BYTES];
        int p = 4;
        for (int i = 0; i < s.length; i++) {
            if (!mask.get(i)) {
                continue;
            }
            int n = DataRegistryImpl.writeToBufferCubic(chunk, s[i], scratch);
            if (p + 4 + n + BIOME_BYTES > out.length) {
                out = Arrays.copyOf(out, Math.max(out.length * 2, p + 4 + n + BIOME_BYTES));
            }
            putInt(out, p, n);
            System.arraycopy(scratch, 0, out, p + 4, n);
            p += 4 + n;
        }
        if (full) {
            ByteBuffer.wrap(out, p, BIOME_BYTES)
                .asShortBuffer()
                .put(SectionBlocks.biomes(chunk));
            p += BIOME_BYTES;
        }
        putInt(out, 0, p);
        return p == out.length ? out : Arrays.copyOf(out, p);
    }

    /** Читает секции маски в уже созданные секции чанка и биомы полного чанка */
    public static void read(Chunk chunk, byte[] data, int offset, SectionMask mask, boolean full) {
        ExtendedBlockStorage[] s = chunk.getBlockStorageArray();
        int p = offset + 4;
        for (int i = 0; i < s.length; i++) {
            if (mask.get(i)) {
                int n = getInt(data, p);
                DataRegistryImpl.readFromBufferCubic(chunk, s[i], Arrays.copyOfRange(data, p + 4, p + 4 + n));
                p += 4 + n;
            }
        }
        if (full) {
            short[] biomes = new short[256];
            ByteBuffer.wrap(data, p, BIOME_BYTES)
                .asShortBuffer()
                .get(biomes);
            SectionBlocks.setBiomes(chunk, biomes);
        }
    }

    /** Длина данных чанка, который начинается с offset */
    public static int length(byte[] data, int offset) {
        return getInt(data, offset);
    }

    /** Наибольшая длина данных чанка */
    public static long maxLength(int sections) {
        return 4 + (4L + DataRegistryImpl.maxPacketSizeCubic()) * sections + BIOME_BYTES;
    }

    /** Проверка принятого: ровно столько чанков, сколько масок, и длины секций сходятся */
    public static void check(byte[] data, SectionMask[] masks, boolean full) throws IOException {
        int p = 0;
        for (SectionMask mask : masks) {
            int start = p;
            p += 4;
            for (int i = mask.bitCount(); i > 0; i--) {
                p = skipSection(data, p);
            }
            p += full ? BIOME_BYTES : 0;
            if (p > data.length || p - start != getInt(data, start)) {
                throw new IOException("Bad ChunkAPI chunk data length");
            }
        }
        if (p != data.length) {
            throw new IOException("Bad ChunkAPI chunk data: " + p + " of " + data.length + " bytes");
        }
    }

    private static int skipSection(byte[] data, int p) throws IOException {
        int n = p + 4 <= data.length ? getInt(data, p) : -1;
        if (n < 0 || p + 4L + n > data.length) {
            throw new IOException("Bad ChunkAPI section length " + n);
        }
        return p + 4 + n;
    }

    private static void putInt(byte[] a, int p, int v) {
        ByteBuffer.wrap(a)
            .putInt(p, v);
    }

    private static int getInt(byte[] a, int p) {
        return ByteBuffer.wrap(a)
            .getInt(p);
    }
}

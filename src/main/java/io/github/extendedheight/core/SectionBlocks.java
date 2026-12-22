package io.github.extendedheight.core;

import java.util.Arrays;

import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import com.falsepattern.endlessids.mixin.helpers.ChunkBiomeHook;
import com.falsepattern.endlessids.mixin.helpers.SubChunkBlockHook;

/** Массивы блоков секции и биомов чанка: ванильные или EndlessIDs, который к ванильным геттерам не пускает */
public final class SectionBlocks {

    private static final boolean ENDLESS_IDS = SectionBlocks.class
        .getResource("/com/falsepattern/endlessids/mixin/helpers/SubChunkBlockHook.class") != null;
    /** Расширения EndlessIDs выключаются в его конфиге по отдельности */
    private static final boolean BLOCKS = ENDLESS_IDS && Endless.blocks();
    private static final boolean BIOMES = ENDLESS_IDS && Endless.biomes();

    private SectionBlocks() {}

    /** id блоков могут быть больше 4095 */
    public static boolean extendedIds() {
        return BLOCKS;
    }

    /** Младшие 8 бит id */
    public static byte[] lsb(ExtendedBlockStorage ebs) {
        return BLOCKS ? Endless.of(ebs)
            .eid$getB1() : ebs.getBlockLSBArray();
    }

    /** Биты 8–11 id или null */
    public static NibbleArray msb(ExtendedBlockStorage ebs) {
        return BLOCKS ? Endless.of(ebs)
            .eid$getB2Low() : ebs.getBlockMSBArray();
    }

    /** Биты 8–11 id; выделяются, если их ещё нет */
    public static NibbleArray createMsb(ExtendedBlockStorage ebs) {
        NibbleArray msb = msb(ebs);
        if (msb == null) {
            msb = new NibbleArray(4096, 4);
            if (BLOCKS) {
                Endless.of(ebs)
                    .eid$setB2Low(msb);
            } else {
                ebs.setBlockMSBArray(msb);
            }
        }
        return msb;
    }

    /** Младшие 4 бита метаданных */
    public static NibbleArray meta(ExtendedBlockStorage ebs) {
        return BLOCKS ? Endless.of(ebs)
            .eid$getM1Low() : ebs.getMetadataArray();
    }

    /** В секции есть id больше 4095 или метаданные больше 15: одних lsb, msb и meta мало */
    public static boolean isWide(ExtendedBlockStorage ebs) {
        return BLOCKS && Endless.isWide(Endless.of(ebs));
    }

    /** id блока по индексу y << 8 | z << 4 | x */
    public static int id(ExtendedBlockStorage ebs, int i) {
        int id = lsb(ebs)[i] & 255 | nibble(msb(ebs), i) << 8;
        return BLOCKS ? id | Endless.high(Endless.of(ebs), i) : id;
    }

    private static int nibble(NibbleArray a, int i) {
        return a == null ? 0 : a.data[i >> 1] >> ((i & 1) << 2) & 15;
    }

    /** Блок и метаданные без счётчиков секции */
    public static void put(ExtendedBlockStorage ebs, int x, int y, int z, int id, int meta) {
        if (BLOCKS) {
            Endless.of(ebs)
                .eid$setID(x, y, z, id);
            ebs.setExtBlockMetadata(x, y, z, meta);
            return;
        }
        ebs.getBlockLSBArray()[y << 8 | z << 4 | x] = (byte) id;
        // Как func_150818_a: старшие биты выделяются только для id > 255
        if (id > 255) {
            createMsb(ebs).set(x, y, z, id >> 8 & 15);
        } else if (ebs.getBlockMSBArray() != null) {
            ebs.getBlockMSBArray()
                .set(x, y, z, 0);
        }
        ebs.getMetadataArray()
            .set(x, y, z, meta);
    }

    /** Заливает индексы from…to − 1 (границы чётные) блоком с метаданными 0…15, без счётчиков секции */
    public static void fill(ExtendedBlockStorage ebs, int from, int to, int id, int meta) {
        Arrays.fill(lsb(ebs), from, to, (byte) id);
        fill(id > 255 ? createMsb(ebs) : msb(ebs), from, to, id >> 8);
        fill(meta(ebs), from, to, meta);
        if (id > 4095 || isWide(ebs)) {
            Endless.fillHigh(Endless.of(ebs), from, to, id);
        }
    }

    private static void fill(NibbleArray a, int from, int to, int v) {
        if (a != null) {
            Arrays.fill(a.data, from >> 1, to >> 1, (byte) ((v & 15) * 0x11));
        }
    }

    /** Копирует блоки и метаданные в новую секцию, без света и счётчиков */
    public static void copy(ExtendedBlockStorage from, ExtendedBlockStorage to) {
        System.arraycopy(lsb(from), 0, lsb(to), 0, 4096);
        System.arraycopy(meta(from).data, 0, meta(to).data, 0, 2048);
        NibbleArray msb = msb(from);
        if (msb != null) {
            System.arraycopy(msb.data, 0, createMsb(to).data, 0, 2048);
        }
        if (isWide(from)) {
            Endless.copyWide(Endless.of(from), Endless.of(to));
        }
    }

    /** Блоки и метаданные секций совпадают */
    public static boolean same(ExtendedBlockStorage a, ExtendedBlockStorage b) {
        return Arrays.equals(lsb(a), lsb(b)) && Arrays.equals(meta(a).data, meta(b).data)
            && sameNibbles(msb(a), msb(b))
            && (!BLOCKS || Endless.sameWide(Endless.of(a), Endless.of(b)));
    }

    private static boolean sameNibbles(NibbleArray a, NibbleArray b) {
        return a == null || b == null ? a == b : Arrays.equals(a.data, b.data);
    }

    // ---- биомы: −1 — ещё не задан ----

    /** id биома в виде, в котором его хранит чанк */
    public static short packBiome(int id) {
        return BIOMES ? (short) id : (byte) id;
    }

    /** id биома из хранимого значения; −1 — не задан */
    public static int unpackBiome(short stored) {
        return stored == -1 ? -1 : BIOMES ? stored & 0xFFFF : stored & 255;
    }

    /** Копия биомов чанка */
    public static short[] biomes(Chunk chunk) {
        if (BIOMES) {
            return Endless.biomes(chunk)
                .clone();
        }
        byte[] from = chunk.getBiomeArray();
        short[] out = new short[from.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = from[i];
        }
        return out;
    }

    public static void setBiomes(Chunk chunk, short[] biomes) {
        if (BIOMES) {
            System.arraycopy(biomes, 0, Endless.biomes(chunk), 0, 256);
            return;
        }
        byte[] to = chunk.getBiomeArray();
        for (int i = 0; i < 256; i++) {
            to[i] = (byte) biomes[i];
        }
    }

    /** Обращения к классам EndlessIDs: грузится только вместе с ним */
    private static final class Endless {

        static boolean blocks() {
            return SubChunkBlockHook.class.isAssignableFrom(ExtendedBlockStorage.class);
        }

        static boolean biomes() {
            return ChunkBiomeHook.class.isAssignableFrom(Chunk.class);
        }

        static SubChunkBlockHook of(ExtendedBlockStorage ebs) {
            return (SubChunkBlockHook) (Object) ebs;
        }

        static short[] biomes(Chunk chunk) {
            return ((ChunkBiomeHook) (Object) chunk).getBiomeShortArray();
        }

        static boolean isWide(SubChunkBlockHook s) {
            return s.eid$getB2High() != null || s.eid$getM1High() != null;
        }

        /** Биты id с 12-го */
        static int high(SubChunkBlockHook s, int i) {
            NibbleArray b2 = s.eid$getB2High();
            if (b2 == null) {
                return 0;
            }
            byte[] b3 = s.eid$getB3();
            return nibble(b2, i) << 12 | (b3 == null ? 0 : (b3[i] & 255) << 16);
        }

        /** Старшие части id; метаданные больше 15 сбрасываются */
        static void fillHigh(SubChunkBlockHook s, int from, int to, int id) {
            if (id > 4095 && s.eid$getB2High() == null) {
                s.eid$createB2High();
            }
            if (id > 0xFFFF && s.eid$getB3() == null) {
                s.eid$createB3();
            }
            fill(s.eid$getB2High(), from, to, id >> 12);
            if (s.eid$getB3() != null) {
                Arrays.fill(s.eid$getB3(), from, to, (byte) (id >> 16));
            }
            fill(s.eid$getM1High(), from, to, 0);
            if (s.eid$getM2() != null) {
                Arrays.fill(s.eid$getM2(), from, to, (byte) 0);
            }
        }

        static void copyWide(SubChunkBlockHook from, SubChunkBlockHook to) {
            to.eid$setB2High(clone(from.eid$getB2High()));
            to.eid$setB3(clone(from.eid$getB3()));
            to.eid$setM1High(clone(from.eid$getM1High()));
            to.eid$setM2(clone(from.eid$getM2()));
        }

        static boolean sameWide(SubChunkBlockHook a, SubChunkBlockHook b) {
            return sameNibbles(a.eid$getB2High(), b.eid$getB2High()) && Arrays.equals(a.eid$getB3(), b.eid$getB3())
                && sameNibbles(a.eid$getM1High(), b.eid$getM1High())
                && Arrays.equals(a.eid$getM2(), b.eid$getM2());
        }

        private static NibbleArray clone(NibbleArray n) {
            return n == null ? null : new NibbleArray(n.data.clone(), 4);
        }

        private static byte[] clone(byte[] a) {
            return a == null ? null : a.clone();
        }
    }
}

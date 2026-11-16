package io.github.extendedheight.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import io.github.extendedheight.api.HeightRange;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class SectionMaskTest {

    private static final int[] EDGES = { 0, 1, 62, 63, 64, 65, 126, 127 };

    @Test
    void coversEverySection() {
        assertTrue(SectionMask.BITS >= HeightRange.MAX_SECTIONS);
    }

    @Test
    void edgeBitsAreIndependent() {
        for (int bit : EDGES) {
            SectionMask m = new SectionMask().set(bit);
            assertEquals(1, m.bitCount(), "bit " + bit);
            assertFalse(m.isEmpty());
            for (int i = 0; i < SectionMask.BITS; i++) {
                assertEquals(i == bit, m.get(i), "set " + bit + ", get " + i);
            }
        }
    }

    @Test
    void highBitsDoNotWrapIntoLow() {
        // 1L << 64 == 1L: старый long-вариант молча путал секции 0 и 64
        SectionMask m = new SectionMask().set(64);
        assertEquals(0L, m.lo);
        assertEquals(1L, m.hi);
        m.set(127);
        assertEquals(0L, m.lo);
        assertEquals(Long.MIN_VALUE | 1L, m.hi);
    }

    @Test
    void bitCountAndEmptiness() {
        SectionMask m = new SectionMask();
        assertTrue(m.isEmpty());
        assertEquals(0, m.bitCount());
        for (int bit : EDGES) m.set(bit);
        assertEquals(EDGES.length, m.bitCount());
        m.set(0); // повторная установка не считается дважды
        assertEquals(EDGES.length, m.bitCount());
        m.clear();
        assertTrue(m.isEmpty());
        assertEquals(
            128,
            SectionMask.all()
                .bitCount());
    }

    @Test
    void firstN() {
        for (int n : new int[] { 0, 1, 16, 63, 64, 65, 100, 127, 128 }) {
            SectionMask m = SectionMask.all(n);
            assertEquals(n, m.bitCount(), "n=" + n);
            for (int i = 0; i < SectionMask.BITS; i++) {
                assertEquals(i < n, m.get(i), "n=" + n + ", i=" + i);
            }
        }
        assertEquals(SectionMask.all(), SectionMask.all(128));
        assertThrows(IllegalArgumentException.class, () -> SectionMask.all(129));
        assertThrows(IllegalArgumentException.class, () -> SectionMask.all(-1));
    }

    @Test
    void outOfRangeBits() {
        SectionMask m = SectionMask.all();
        assertFalse(m.get(-1));
        assertFalse(m.get(128));
        assertThrows(IndexOutOfBoundsException.class, () -> new SectionMask().set(128));
        assertThrows(IndexOutOfBoundsException.class, () -> new SectionMask().set(-1));
    }

    @Test
    void wireRoundTrip() {
        SectionMask m = new SectionMask();
        for (int bit : EDGES) m.set(bit);
        ByteBuf buf = Unpooled.buffer();
        m.write(buf);
        new SectionMask().write(buf);
        SectionMask.all()
            .write(buf);
        assertEquals(3 * SectionMask.WIRE_BYTES, buf.readableBytes());
        assertEquals(m, SectionMask.read(buf));
        assertTrue(
            SectionMask.read(buf)
                .isEmpty());
        assertEquals(SectionMask.all(), SectionMask.read(buf));
        assertEquals(0, buf.readableBytes());
        buf.release();
    }

    @Test
    void copyIsIndependent() {
        SectionMask a = new SectionMask().set(5);
        SectionMask b = a.copy();
        a.set(100);
        assertFalse(b.get(100));
        assertTrue(b.get(5));
    }

    @Test
    void bulkHeaderMatchesWireLayout() {
        // int x + int z + две маски
        assertEquals(8 + 2 * SectionMask.WIRE_BYTES, ChunkCodec.BULK_PER_CHUNK_BYTES);
    }

    @Test
    void rawLengthCountsHighSections() {
        SectionMask mask = new SectionMask().set(0)
            .set(127);
        SectionMask add = new SectionMask().set(100);
        assertEquals(
            2 * ChunkCodec.sectionBytes(true) + 2048 + ChunkCodec.BIOME_BYTES,
            ChunkCodec.rawLength(mask, add, true, true));
    }

    @Test
    void largestChunkFitsLengthCheck() throws Exception {
        int worst = ChunkCodec.rawLength(SectionMask.all(128), SectionMask.all(128), true, true);
        ChunkCodec.checkLength(worst, 1);
        assertThrows(java.io.IOException.class, () -> ChunkCodec.checkLength(worst + 1, 1));
        assertEquals(1, ChunkCodec.maxChunksPerBulk(HeightRange.MAX_SECTIONS));
        assertEquals(2, ChunkCodec.maxChunksPerBulk(64));
        assertEquals(5, ChunkCodec.maxChunksPerBulk(16));
    }
}

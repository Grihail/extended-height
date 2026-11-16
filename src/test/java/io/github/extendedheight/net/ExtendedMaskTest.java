package io.github.extendedheight.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ExtendedMaskTest {

    @Test
    void unloadPacketStaysVanilla() {
        assertTrue(
            ExtPackets.extendedMask(true, 0)
                .isEmpty());
        assertTrue(
            ExtPackets.extendedMask(false, 0)
                .isEmpty());
    }

    @Test
    void wholeVanillaChunkMeansEverySection() {
        SectionMask m = ExtPackets.extendedMask(true, 65535);
        assertEquals(SectionMask.all(), m);
        assertTrue(m.get(0));
        assertTrue(m.get(63));
        assertTrue(m.get(64));
        assertTrue(m.get(127));
    }

    @Test
    void otherMasksKeepTheirBits() {
        assertEquals(new SectionMask(0b101L, 0L), ExtPackets.extendedMask(false, 0b101));
        assertEquals(new SectionMask(0xFFFFL, 0L), ExtPackets.extendedMask(false, 65535));
        assertEquals(new SectionMask(0b1001L, 0L), ExtPackets.extendedMask(true, 0b1001));
        // знаковый int не расползается в старшие биты
        assertEquals(new SectionMask(0xFFFFFFFFL, 0L), ExtPackets.extendedMask(false, -1));
    }
}

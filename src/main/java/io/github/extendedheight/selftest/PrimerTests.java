package io.github.extendedheight.selftest;

import java.util.Arrays;
import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.WorldServer;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.ExtendedChunkPrimer;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.api.gen.SectionWriter;
import io.github.extendedheight.core.EhConfig;

/** Шаг 4 плана: тесты ExtendedChunkPrimer в фазе write */
final class PrimerTests {

    private final SelfTest report;
    private final WorldServer ext;
    private final WorldServer overworld;

    PrimerTests(SelfTest report, WorldServer ext, WorldServer overworld) {
        this.report = report;
        this.ext = ext;
        this.overworld = overworld;
    }

    void run() {
        ExtendedChunkPrimer p = new ExtendedChunkPrimer(ext);
        HeightRange range = p.range();
        int[] ys = { -256, -255, -1, 0, 15, 16, 255, 256, 318, 319 };
        for (int i = 0; i < ys.length; i++) {
            p.setBlock(3, ys[i], 5, Blocks.wool, i);
        }
        p.setBlock(3, -257, 5, Blocks.stone, 0);
        p.setBlock(3, 320, 5, Blocks.stone, 0);
        p.setBlock(7, -100, 7, Blocks.stone, 0);
        p.setBlock(7, -100, 7, Blocks.air, 0); // секция -7 снова опустошается
        p.setBlock(9, 100, 9, Blocks.air, 0); // воздух в отсутствующую секцию ничего не выделяет
        p.setBlock(1, 130, 1, Blocks.stone, 0);
        p.setBiome(3, 5, BiomeGenBase.desert);

        boolean primerReads = p.getBlock(3, -1, 5) == Blocks.wool && p.getMeta(3, -1, 5) == 2
            && p.getBlock(3, -257, 5) == Blocks.air;
        Chunk c = p.toChunk(ext, 2000, 2000);

        int wrong = 0;
        for (int i = 0; i < ys.length; i++) {
            if (c.getBlock(3, ys[i], 5) != Blocks.wool || c.getBlockMetadata(3, ys[i], 5) != i) {
                wrong++;
            }
        }
        report.check(
            "primer: blocks at y -256..319 (section boundaries) land in the chunk",
            wrong == 0 && primerReads,
            wrong + " wrong, primer reads " + primerReads);
        ExtendedBlockStorage[] s = c.getBlockStorageArray();
        boolean yBases = true;
        for (int i = 0; i < s.length; i++) {
            if (s[i] != null && s[i].getYLocation() != (range.minSection() + i) << 4) {
                yBases = false;
            }
        }
        report.check(
            "primer: sections carry their real base y; emptied and air-only sections stay absent",
            yBases && s.length == range.sectionCount()
                && s[range.sectionIndex(-100)] == null
                && s[range.sectionIndex(100)] == null,
            "sections " + s.length);
        report.check(
            "primer: column biome written, unset columns keep 'not set' (255)",
            (c.getBiomeArray()[5 << 4 | 3] & 255) == BiomeGenBase.desert.biomeID && (c.getBiomeArray()[0] & 255) == 255,
            c.getBiomeArray()[5 << 4 | 3] & 255);
        // Верхний ряд верхней секции generateSkylightMap не сканирует — проверяем столбец ниже
        report.check(
            "primer: height map and sky light (generateSkylightMap): stone at 130 -> 131, empty column minY, no sky light under wool",
            c.getHeightValue(1, 1) == 131 && c.getHeightValue(0, 0) == range.minY
                && c.getSavedLightValue(EnumSkyBlock.Sky, 1, 131, 1) == 15
                && c.getSavedLightValue(EnumSkyBlock.Sky, 3, 200, 5) == 0,
            c.getHeightValue(1, 1) + " / "
                + c.getHeightValue(0, 0)
                + " / "
                + c.getSavedLightValue(EnumSkyBlock.Sky, 1, 131, 1)
                + " / "
                + c.getSavedLightValue(EnumSkyBlock.Sky, 3, 200, 5));

        boolean reuse = false;
        try {
            p.setBlock(0, 0, 0, Blocks.stone, 0);
        } catch (IllegalStateException e) {
            reuse = true;
        }
        boolean mismatch = false;
        try {
            new ExtendedChunkPrimer(ext).toChunk(overworld, 2000, 2000);
        } catch (IllegalArgumentException e) {
            mismatch = true;
        }
        report.check(
            "primer: reuse after toChunk and a world of another range are refused",
            reuse && mismatch,
            reuse + " / " + mismatch);
        sectionWriter(report, ext);
    }

    private static final Block[] PALETTE = { Blocks.air, Blocks.stone, Blocks.dirt, Blocks.grass, Blocks.glass,
        Blocks.leaves, Blocks.water, Blocks.glowstone, Blocks.wool, Blocks.ice };

    /** G4: SectionWriter + чистый свет побитно равны setBlock + generateSkylightMap */
    static void sectionWriter(SelfTest report, WorldServer world) {
        boolean pure = EhConfig.primerPureLight;
        int chunks = 0, diffs = 0;
        String first = "";
        try {
            for (int seed = 1; seed <= 6; seed++) {
                EhConfig.primerPureLight = false;
                ExtendedChunkPrimer a = new ExtendedChunkPrimer(world);
                EhConfig.primerPureLight = true;
                ExtendedChunkPrimer b = new ExtendedChunkPrimer(world);
                script(a, b, new Random(seed * 7919L), seed);
                EhConfig.primerPureLight = false;
                Chunk ca = a.toChunk(world, 3000 + seed, 3000);
                EhConfig.primerPureLight = true;
                Chunk cb = b.toChunk(world, 3000 + seed, 3000);
                String d = diff(ca, cb);
                chunks++;
                if (d != null) {
                    diffs++;
                    if (first.isEmpty()) {
                        first = "seed " + seed + ": " + d;
                    }
                }
            }
        } finally {
            EhConfig.primerPureLight = pure;
        }
        report.check(
            "primer G4: SectionWriter + pure sky light equal setBlock + generateSkylightMap bit for bit",
            diffs == 0,
            chunks + " chunks, " + diffs + " differ " + first);

        ExtendedChunkPrimer p = new ExtendedChunkPrimer(world);
        HeightRange range = p.range();
        int sy = range.minSection() + 2;
        SectionWriter w = p.section(sy);
        boolean emptyAtStart = w.isEmpty();
        w.set(1, 2, 3, Blocks.air);
        boolean airAllocatesNothing = w.isEmpty();
        w.fillColumn(4, 4, 0, 9, Blocks.glass, 0);
        w.set(4, 5, 4, Blocks.stone, 3);
        int top = w.topOpaque(4, 4), none = w.topOpaque(0, 0);
        w.set(4, 5, 4, Blocks.air);
        int topAfter = w.topOpaque(4, 4);
        boolean notEmpty = !w.isEmpty();
        w.fill(Blocks.air, 0);
        report.check(
            "primer G4: SectionWriter isEmpty / topOpaque / get / fill",
            emptyAtStart && airAllocatesNothing
                && top == 5
                && none == -1
                && topAfter == -1
                && notEmpty
                && w.isEmpty()
                && w.baseY() == sy << 4
                && p.section(sy) == w,
            emptyAtStart + " " + airAllocatesNothing + " " + top + " " + none + " " + topAfter + " " + notEmpty);
    }

    /** Одни и те же операции: в a через setBlock, в b через SectionWriter */
    private static void script(ExtendedChunkPrimer a, ExtendedChunkPrimer b, Random r, int seed) {
        HeightRange range = a.range();
        int sections = range.sectionCount();
        for (int op = 0; op < 400; op++) {
            int sy = range.minSection() + r.nextInt(sections);
            Block block = PALETTE[r.nextInt(PALETTE.length)];
            int meta = r.nextInt(16);
            SectionWriter w = b.section(sy);
            int kind = r.nextInt(10);
            if (kind == 0) {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            a.setBlock(x, (sy << 4) + y, z, block, meta);
                        }
                    }
                }
                w.fill(block, meta);
            } else if (kind <= 2) {
                int y = r.nextInt(16);
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        a.setBlock(x, (sy << 4) + y, z, block, meta);
                    }
                }
                w.fillLayer(y, block, meta);
            } else if (kind <= 5) {
                int x = r.nextInt(16), z = r.nextInt(16), y0 = r.nextInt(16), y1 = y0 + r.nextInt(16 - y0);
                for (int y = y0; y <= y1; y++) {
                    a.setBlock(x, (sy << 4) + y, z, block, meta);
                }
                w.fillColumn(x, z, y0, y1, block, meta);
            } else {
                for (int n = 0; n < 40; n++) {
                    int x = r.nextInt(16), y = r.nextInt(16), z = r.nextInt(16);
                    a.setBlock(x, (sy << 4) + y, z, block, meta);
                    w.set(x, y, z, block, meta);
                }
            }
        }
        // Смешанная запись: setBlock поверх писателя в b
        if (seed % 2 == 0) {
            for (int n = 0; n < 200; n++) {
                int x = r.nextInt(16), y = range.minY + r.nextInt(range.maxY - range.minY + 1), z = r.nextInt(16);
                Block block = PALETTE[r.nextInt(PALETTE.length)];
                a.setBlock(x, y, z, block, 1);
                b.setBlock(x, y, z, block, 1);
            }
        }
    }

    /** Первое расхождение чанков или null */
    private static String diff(Chunk a, Chunk b) {
        ExtendedBlockStorage[] sa = a.getBlockStorageArray(), sb = b.getBlockStorageArray();
        for (int i = 0; i < sa.length; i++) {
            if ((sa[i] == null) != (sb[i] == null)) {
                return "section " + i + " presence";
            }
            if (sa[i] == null) {
                continue;
            }
            if (sa[i].getYLocation() != sb[i].getYLocation() || sa[i].isEmpty() != sb[i].isEmpty()) {
                return "section " + i + " y/empty";
            }
            if (!Arrays.equals(sa[i].getBlockLSBArray(), sb[i].getBlockLSBArray())) {
                return "section " + i + " blocks";
            }
            if ((sa[i].getBlockMSBArray() == null) != (sb[i].getBlockMSBArray() == null)) {
                return "section " + i + " msb presence";
            }
            if (!Arrays.equals(sa[i].getMetadataArray().data, sb[i].getMetadataArray().data)) {
                return "section " + i + " meta";
            }
            if (!Arrays.equals(sa[i].getBlocklightArray().data, sb[i].getBlocklightArray().data)) {
                return "section " + i + " block light";
            }
            if (sa[i].getSkylightArray() != null
                && !Arrays.equals(sa[i].getSkylightArray().data, sb[i].getSkylightArray().data)) {
                return "section " + i + " sky light";
            }
        }
        if (!Arrays.equals(a.heightMap, b.heightMap)) {
            return "height map";
        }
        if (a.heightMapMinimum != b.heightMapMinimum) {
            return "height map minimum " + a.heightMapMinimum + " / " + b.heightMapMinimum;
        }
        if (!Arrays.equals(a.precipitationHeightMap, b.precipitationHeightMap)) {
            return "precipitation map";
        }
        if (!Arrays.equals(a.getBiomeArray(), b.getBiomeArray())) {
            return "biomes";
        }
        return null;
    }
}

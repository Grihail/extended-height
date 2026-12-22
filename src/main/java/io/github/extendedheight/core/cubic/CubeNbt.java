package io.github.extendedheight.core.cubic;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.core.ExtendedChunkNbt;
import io.github.extendedheight.core.SectionBlocks;

/** NBT куба (раздел 3.2) и колонки (раздел 3.3); массивы секции — общим кодом с ExtendedChunkNbt */
public final class CubeNbt {

    /** Версия записи куба */
    public static final int CUBE_VERSION = 1;
    /** Версия записи колонки */
    public static final int COLUMN_VERSION = 1;
    /** EndlessIDs: старшие части id (биты 12–15, 16–23) и метаданных (4–7, 8–15); пустые не пишутся */
    private static final String[] WIDE = { "AddHigh", "AddTop", "DataHigh", "DataTop" };
    private static boolean wideLost;

    private CubeNbt() {}

    // ---- куб ----

    /** Снимок куба: массивы копируются, списки — копии тегов */
    public static NBTTagCompound writeCube(Cube cube, boolean hasSky) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setByte("V", (byte) CUBE_VERSION);
        ExtendedBlockStorage ebs = cube.storage();
        if (ebs != null) {
            writeSection(tag, ebs, hasSky);
        }
        if (cube.entities != null && cube.entities.tagCount() > 0) {
            tag.setTag("Entities", cube.entities.copy());
        }
        if (cube.tileEntities != null && cube.tileEntities.tagCount() > 0) {
            tag.setTag("TileEntities", cube.tileEntities.copy());
        }
        if (cube.tileTicks != null && cube.tileTicks.tagCount() > 0) {
            tag.setTag("TileTicks", cube.tileTicks.copy());
        }
        if (cube.lightEdges != 0) {
            tag.setByte("LightEdges", (byte) cube.lightEdges);
        }
        if (cube.skyStale) {
            tag.setBoolean("SkyStale", true);
        }
        if (cube.inhabitedTime != 0) {
            tag.setLong("InhabitedTime", cube.inhabitedTime);
        }
        if (cube.mods != null && !cube.mods.hasNoTags()) {
            tag.setTag("Mods", cube.mods.copy());
        }
        return tag;
    }

    /** Куб из NBT; битые массивы — IllegalArgumentException */
    public static Cube readCube(NBTTagCompound tag, int cx, int cy, int cz, boolean hasSky) {
        int version = tag.getByte("V");
        if (version != CUBE_VERSION) {
            throw new IllegalArgumentException("Unknown cube record version " + version);
        }
        Cube cube = new Cube(cx, cy, cz);
        if (tag.hasKey("Blocks", 7)) {
            checkLength(tag, "Blocks", 4096, true);
            checkLength(tag, "Add", 2048, false);
            checkLength(tag, "Data", 2048, true);
            checkLength(tag, "BlockLight", 2048, true);
            if (hasSky) {
                checkLength(tag, "SkyLight", 2048, true);
            }
            ExtendedBlockStorage ebs = ExtendedChunkNbt.readSection(tag, cy << 4, hasSky);
            readWide(tag, ebs);
            cube.setStorage(ebs);
        }
        if (tag.hasKey("Entities", 9)) {
            cube.entities = tag.getTagList("Entities", 10);
        }
        if (tag.hasKey("TileEntities", 9)) {
            cube.tileEntities = tag.getTagList("TileEntities", 10);
        }
        if (tag.hasKey("TileTicks", 9)) {
            cube.tileTicks = tag.getTagList("TileTicks", 10);
        }
        cube.lightEdges = tag.getByte("LightEdges") & Cube.EDGE_ALL;
        cube.skyStale = tag.getBoolean("SkyStale");
        cube.inhabitedTime = tag.getLong("InhabitedTime");
        if (tag.hasKey("Mods", 10)) {
            cube.mods = tag.getCompoundTag("Mods");
        }
        cube.setState(CubeState.STORED);
        return cube;
    }

    /** Массивы секции под ванильными именами */
    public static void writeSection(NBTTagCompound tag, ExtendedBlockStorage ebs, boolean hasSky) {
        tag.setByteArray(
            "Blocks",
            SectionBlocks.lsb(ebs)
                .clone());
        NibbleArray msb = SectionBlocks.msb(ebs);
        if (msb != null) {
            tag.setByteArray("Add", msb.data.clone());
        }
        tag.setByteArray("Data", SectionBlocks.meta(ebs).data.clone());
        if (SectionBlocks.isWide(ebs)) {
            for (int k = 0; k < WIDE.length; k++) {
                byte[] a = SectionBlocks.widePart(ebs, k);
                if (a != null && !isZero(a)) {
                    tag.setByteArray(WIDE[k], a.clone());
                }
            }
        }
        tag.setByteArray("BlockLight", ebs.getBlocklightArray().data.clone());
        if (hasSky) {
            tag.setByteArray("SkyLight", ebs.getSkylightArray().data.clone());
        }
    }

    /** Старшие части; без EndlessIDs блок с id больше 4095 становится воздухом */
    private static void readWide(NBTTagCompound tag, ExtendedBlockStorage ebs) {
        byte[][] parts = null;
        for (int k = 0; k < WIDE.length; k++) {
            if (tag.hasKey(WIDE[k], 7)) {
                checkLength(tag, WIDE[k], SectionBlocks.widePartLength(k), false);
                if (parts == null) {
                    parts = new byte[WIDE.length][];
                }
                parts[k] = tag.getByteArray(WIDE[k]);
            }
        }
        if (parts == null) {
            return;
        }
        if (SectionBlocks.extendedIds()) {
            SectionBlocks.setWideParts(ebs, parts);
        } else {
            for (int i = 0; i < 4096; i++) {
                if (parts[0] != null && (parts[0][i >> 1] >> ((i & 1) << 2) & 15) != 0
                    || parts[1] != null && parts[1][i] != 0) {
                    SectionBlocks.put(ebs, i & 15, i >> 8, i >> 4 & 15, 0, 0);
                }
            }
            if (!wideLost) {
                wideLost = true;
                ExtendedHeightMod.LOG
                    .warn("This cubic world has blocks with ids above 4095: without EndlessIDs they are read as air");
            }
        }
        ebs.removeInvalidBlocks();
    }

    private static boolean isZero(byte[] a) {
        for (byte v : a) {
            if (v != 0) {
                return false;
            }
        }
        return true;
    }

    private static void checkLength(NBTTagCompound tag, String key, int length, boolean required) {
        if (!tag.hasKey(key, 7)) {
            if (required) {
                throw new IllegalArgumentException("Cube record has no " + key);
            }
            return;
        }
        int actual = tag.getByteArray(key).length;
        if (actual != length) {
            throw new IllegalArgumentException("Cube record " + key + " has " + actual + " bytes, expected " + length);
        }
    }

    // ---- колонка ----

    public static NBTTagCompound writeColumn(ColumnData col) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("xPos", col.cx);
        tag.setInteger("zPos", col.cz);
        tag.setByte("V", (byte) COLUMN_VERSION);
        tag.setByteArray("Biomes", SectionBlocks.biomeLow(col.biomes));
        byte[] biomeHigh = SectionBlocks.biomeHigh(col.biomes);
        if (biomeHigh != null) {
            tag.setByteArray("BiomesHigh", biomeHigh);
        }
        tag.setLong("InhabitedTime", col.inhabitedTime);
        tag.setLong("LastUpdate", col.lastUpdate);
        tag.setBoolean("Pop", col.populated);
        tag.setTag("Surf", col.surface.writeNbt());
        if (col.pending != null && !col.pending.hasNoTags()) {
            tag.setTag("Pending", col.pending.copy());
        }
        if (col.tileCubes.length > 0) {
            tag.setIntArray("TileCubes", col.tileCubes.clone());
        }
        if (col.generated.length > 0) {
            tag.setIntArray("Gen", col.generated.clone());
        }
        if (col.level != null) {
            tag.setTag("Level", col.level.copy());
        }
        return tag;
    }

    public static ColumnData readColumn(NBTTagCompound tag, int cx, int cz) {
        int version = tag.getByte("V");
        if (version != COLUMN_VERSION) {
            throw new IllegalArgumentException("Unknown column record version " + version);
        }
        if (tag.getInteger("xPos") != cx || tag.getInteger("zPos") != cz) {
            throw new IllegalArgumentException(
                "Column record is for " + tag
                    .getInteger("xPos") + "," + tag.getInteger("zPos") + ", not " + cx + "," + cz);
        }
        ColumnData col = new ColumnData(cx, cz);
        byte[] biomes = tag.getByteArray("Biomes");
        if (biomes.length != 256) {
            throw new IllegalArgumentException("Column record has " + biomes.length + " biome bytes");
        }
        byte[] biomeHigh = tag.hasKey("BiomesHigh", 7) ? tag.getByteArray("BiomesHigh") : null;
        if (biomeHigh != null && biomeHigh.length != 256) {
            throw new IllegalArgumentException("Column record has " + biomeHigh.length + " high biome bytes");
        }
        col.biomes = SectionBlocks.biomesOf(biomes, biomeHigh);
        col.inhabitedTime = tag.getLong("InhabitedTime");
        col.lastUpdate = tag.getLong("LastUpdate");
        col.populated = tag.getBoolean("Pop");
        col.surface = SurfaceIndex.readNbt(tag.getCompoundTag("Surf"));
        if (tag.hasKey("Pending", 10)) {
            col.pending = tag.getCompoundTag("Pending");
        }
        col.tileCubes = tag.getIntArray("TileCubes");
        col.generated = tag.getIntArray("Gen");
        if (tag.hasKey("Level", 10)) {
            col.level = tag.getCompoundTag("Level");
        }
        return col;
    }
}

package io.github.extendedheight.selftest;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MathHelper;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.core.SectionBlocks;

/** Хеши чанка для A/B (FNV-1a 64): full — всё сохраняемое, кроме сущностей; terrain — блоки, meta и биомы */
public final class ChunkHash {

    private long h = 0xcbf29ce484222325L;

    private ChunkHash() {}

    private void b(int v) {
        h ^= v & 0xFF;
        h *= 0x100000001b3L;
    }

    private void i(int v) {
        b(v);
        b(v >> 8);
        b(v >> 16);
        b(v >> 24);
    }

    private void bytes(byte[] a) {
        long x = h;
        for (byte v : a) {
            x ^= v & 0xFF;
            x *= 0x100000001b3L;
        }
        h = x;
    }

    private void biomes(Chunk chunk) {
        for (short v : SectionBlocks.biomes(chunk)) {
            b(v);
        }
    }

    private void str(String s) {
        i(s.length());
        for (int k = 0; k < s.length(); k++) {
            i(s.charAt(k));
        }
    }

    /** Ниббл-массив: отсутствующий и нулевой равны (MSB выделяется лениво) */
    private void nibbles(NibbleArray n) {
        if (n == null || allZero(n.data)) {
            b(0);
        } else {
            b(1);
            bytes(n.data);
        }
    }

    private static boolean allZero(byte[] a) {
        for (byte v : a) {
            if (v != 0) {
                return false;
            }
        }
        return true;
    }

    /** {full, terrain, свет, карта высот, флаги, тайлы, сущности}: части — для поиска причины расхождения */
    public static long[] of(Chunk chunk) {
        ChunkHash full = new ChunkHash(), terrain = new ChunkHash(), light = new ChunkHash();
        ChunkHash height = new ChunkHash(), flags = new ChunkHash(), tileHash = new ChunkHash();
        ChunkHash entityHash = new ChunkHash();
        ExtendedBlockStorage[] sections = chunk.getBlockStorageArray();
        for (int s = 0; s < sections.length; s++) {
            ExtendedBlockStorage ebs = sections[s];
            if (ebs == null) {
                continue;
            }
            full.i(s);
            full.i(ebs.getYLocation());
            full.bytes(SectionBlocks.lsb(ebs));
            full.nibbles(SectionBlocks.msb(ebs));
            full.nibbles(SectionBlocks.meta(ebs));
            full.bytes(ebs.getBlocklightArray().data);
            full.nibbles(ebs.getSkylightArray());
            light.i(ebs.getYLocation());
            light.bytes(ebs.getBlocklightArray().data);
            light.nibbles(ebs.getSkylightArray());
            // Пустая секция (только свет) рельефа не меняет
            if (!ebs.isEmpty()) {
                terrain.i(ebs.getYLocation());
                terrain.bytes(SectionBlocks.lsb(ebs));
                terrain.nibbles(SectionBlocks.msb(ebs));
                terrain.nibbles(SectionBlocks.meta(ebs));
            }
        }
        full.biomes(chunk);
        terrain.biomes(chunk);
        for (int v : chunk.heightMap) {
            full.i(v);
            height.i(v);
        }
        full.b(chunk.isTerrainPopulated ? 1 : 0);
        full.b(chunk.isLightPopulated ? 1 : 0);
        flags.b(chunk.isTerrainPopulated ? 1 : 0);
        flags.b(chunk.isLightPopulated ? 1 : 0);
        // Тайлы — канонический NBT по возрастанию позиции
        TreeSet<String> tiles = new TreeSet<>();
        for (Object o : chunk.chunkTileEntityMap.values()) {
            NBTTagCompound tag = new NBTTagCompound();
            ((TileEntity) o).writeToNBT(tag);
            tiles.add(canonical(tag));
        }
        for (String t : tiles) {
            full.str(t);
            tileHash.str(t);
        }
        // Сущности вне full: вид группы (а от него число и позиции) ваниль берёт из несеянного world.rand
        List<String> entities = new ArrayList<>();
        for (List<?> list : chunk.entityLists) {
            for (Object o : list) {
                Entity e = (Entity) o;
                // Выпавшие предметы и опыт: шанс дропа ваниль берёт из несеянного world.rand
                if (e instanceof net.minecraft.entity.item.EntityItem
                    || e instanceof net.minecraft.entity.item.EntityXPOrb) {
                    continue;
                }
                // Вид животного performWorldGenSpawning берёт из world.rand, позиции — из сеянного rand чанка
                entities.add(
                    "@" + MathHelper.floor_double(
                        e.posX) + "," + MathHelper.floor_double(e.posY) + "," + MathHelper.floor_double(e.posZ));
            }
        }
        entities.sort(null);
        for (String e : entities) {
            entityHash.str(e);
        }
        return new long[] { full.h, terrain.h, light.h, height.h, flags.h, tileHash.h, entityHash.h };
    }

    /** NBT с ключами по алфавиту */
    static String canonical(NBTBase tag) {
        if (tag instanceof NBTTagCompound) {
            NBTTagCompound c = (NBTTagCompound) tag;
            @SuppressWarnings("unchecked")
            Set<String> keys = new TreeSet<>(c.func_150296_c());
            StringBuilder sb = new StringBuilder("{");
            for (String k : keys) {
                sb.append(k)
                    .append(':')
                    .append(canonical(c.getTag(k)))
                    .append(',');
            }
            return sb.append('}')
                .toString();
        }
        if (tag instanceof NBTTagList) {
            NBTTagList list = (NBTTagList) tag.copy();
            StringBuilder sb = new StringBuilder("[");
            while (list.tagCount() > 0) {
                sb.append(canonical(list.removeTag(0)))
                    .append(',');
            }
            return sb.append(']')
                .toString();
        }
        return String.valueOf(tag);
    }
}

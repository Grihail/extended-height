package io.github.extendedheight.client;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.core.ChunkApi;
import io.github.extendedheight.net.SectionMask;

/** Порт клиентского Chunk.fillChunk для расширенных пакетов: 128-битные маски, бит i — storageArrays[i] */
public final class ClientChunkFill {

    private ClientChunkFill() {}

    @SuppressWarnings("unchecked")
    public static void fill(Chunk chunk, byte[] data, int k, SectionMask mask, SectionMask addMask, boolean full,
        HeightRange range) {
        for (Object o : chunk.chunkTileEntityMap.values()) {
            TileEntity te = (TileEntity) o;
            te.updateContainingBlockInfo();
            te.getBlockMetadata();
            te.getBlockType();
        }

        ExtendedBlockStorage[] s = chunk.getBlockStorageArray();
        boolean sky = !chunk.worldObj.provider.hasNoSky;
        int minSection = range.minSection();

        for (int l = 0; l < s.length; ++l) {
            if (mask.get(l)) {
                if (s[l] == null) {
                    s[l] = new ExtendedBlockStorage(l + minSection << 4, sky);
                }
            } else if (full && s[l] != null) {
                s[l] = null;
            }
        }
        if (ChunkApi.active()) {
            ChunkApi.read(chunk, data, k, mask, full);
        } else {
            readSections(chunk, s, data, k, mask, addMask, full, sky);
        }
        for (int l = 0; l < s.length; ++l) {
            if (s[l] != null && mask.get(l)) {
                s[l].removeInvalidBlocks();
            }
        }

        chunk.isLightPopulated = true;
        chunk.isTerrainPopulated = true;
        chunk.generateHeightMap();

        List<TileEntity> invalid = new ArrayList<>();
        for (Object o : chunk.chunkTileEntityMap.values()) {
            TileEntity te = (TileEntity) o;
            int x = te.xCoord & 15;
            int y = te.yCoord;
            int z = te.zCoord & 15;
            Block block = te.getBlockType();
            Block now = chunk.getBlock(x, y, z);
            int meta = chunk.getBlockMetadata(x, y, z);
            if ((block != now || te.blockMetadata != meta)
                && te.shouldRefresh(block, now, te.blockMetadata, meta, chunk.worldObj, x, y, z)) {
                invalid.add(te);
            }
            te.updateContainingBlockInfo();
        }
        for (TileEntity te : invalid) {
            te.invalidate();
        }
        createTileEntities(chunk, s, mask);
    }

    /** Данные в порядке ванильного S21: блоки, метаданные, свет, старшие биты id, биомы */
    private static void readSections(Chunk chunk, ExtendedBlockStorage[] s, byte[] data, int k, SectionMask mask,
        SectionMask addMask, boolean full, boolean sky) {
        for (int l = 0; l < s.length; ++l) {
            if (mask.get(l)) {
                byte[] lsb = s[l].getBlockLSBArray();
                System.arraycopy(data, k, lsb, 0, lsb.length);
                k += lsb.length;
            }
        }
        for (int l = 0; l < s.length; ++l) {
            if (mask.get(l) && s[l] != null) {
                k = copy(data, k, s[l].getMetadataArray());
            }
        }
        for (int l = 0; l < s.length; ++l) {
            if (mask.get(l) && s[l] != null) {
                k = copy(data, k, s[l].getBlocklightArray());
            }
        }
        if (sky) {
            for (int l = 0; l < s.length; ++l) {
                if (mask.get(l) && s[l] != null) {
                    k = copy(data, k, s[l].getSkylightArray());
                }
            }
        }
        for (int l = 0; l < s.length; ++l) {
            if (addMask.get(l)) {
                if (s[l] == null) {
                    k += 2048;
                } else {
                    NibbleArray msb = s[l].getBlockMSBArray();
                    if (msb == null) {
                        msb = s[l].createBlockMSBArray();
                    }
                    k = copy(data, k, msb);
                }
            } else if (full && s[l] != null && s[l].getBlockMSBArray() != null) {
                s[l].clearMSBArray();
            }
        }
        if (full) {
            byte[] biomes = chunk.getBiomeArray();
            System.arraycopy(data, k, biomes, 0, biomes.length);
        }
    }

    /**
     * Тайлы блоков, которым они положены, но которых сервер не прислал (у них нет пакета описания: портал Края и
     * т. п.). Ванильный fillChunk их не создаёт — их лениво создаёт ванильный сборщик чанков через
     * ChunkCache.getTileEntity. Angelica так не делает: она создаёт их сразу в fillChunk (2.2.44), а его при
     * расширенных пакетах заменяет этот класс, и без этого шага такие тайлы под Angelica не появлялись вовсе
     * (портал Края пропадал после смены измерения или перезахода).
     */
    private static void createTileEntities(Chunk chunk, ExtendedBlockStorage[] s, SectionMask mask) {
        for (int l = 0; l < s.length; ++l) {
            ExtendedBlockStorage st = s[l];
            if (!mask.get(l) || st == null || st.isEmpty()) {
                continue;
            }
            int baseY = st.getYLocation();
            for (int y = 0; y < 16; ++y) {
                for (int z = 0; z < 16; ++z) {
                    for (int x = 0; x < 16; ++x) {
                        Block block = st.getBlockByExtId(x, y, z);
                        if (block == Blocks.air || !block.hasTileEntity(st.getExtBlockMetadata(x, y, z))) {
                            continue;
                        }
                        ChunkPosition pos = new ChunkPosition(x, baseY + y, z);
                        TileEntity te = (TileEntity) chunk.chunkTileEntityMap.get(pos);
                        if (te != null && te.isInvalid()) {
                            chunk.chunkTileEntityMap.remove(pos);
                            te = null;
                        }
                        if (te == null) {
                            chunk.func_150806_e(x, baseY + y, z); // creates it, as the vanilla renderer's lookup does
                        }
                    }
                }
            }
        }
    }

    private static int copy(byte[] data, int k, NibbleArray nibbles) {
        System.arraycopy(data, k, nibbles.data, 0, nibbles.data.length);
        return k + nibbles.data.length;
    }
}

package io.github.extendedheight.core.gen;

import net.minecraft.block.Block;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.HeightRange;

/**
 * G4: первичный небесный свет и карта высот новой колонки — чистая функция над секциями, без World.
 * Побитно повторяет generateSkylightMap расширенного чанка (MixinChunkLight); непрозрачность — Block.getLightOpacity()
 * без координат (как у блоков, не переопределяющих версию с миром).
 */
public final class ColumnSkylight {

    private ColumnSkylight() {}

    /**
     * Пишет небесный свет в секции и высоты в heightMap (только столбцы с блоком выше minY; остальные не трогает).
     * Секции — итоговые (пустые уже null). Возвращает heightMapMinimum.
     */
    public static int compute(ExtendedBlockStorage[] sections, HeightRange range, boolean sky, int[] heightMap) {
        int minY = range.minY;
        int topIndex = sections.length - 1;
        while (topIndex >= 0 && sections[topIndex] == null) {
            topIndex--;
        }
        // getTopFilledSegment: yBase верхней секции или minY, если секций нет
        int top = topIndex >= 0 ? sections[topIndex].getYLocation() : minY;
        int minSection = range.minSection();
        int heightMapMinimum = Integer.MAX_VALUE;

        for (int x = 0; x < 16; ++x) {
            for (int z = 0; z < 16; ++z) {
                int h = top + 16 - 1;
                while (h > minY && opacity(sections, minSection, x, h - 1, z) == 0) {
                    --h;
                }
                if (h > minY) {
                    heightMap[z << 4 | x] = h;
                    if (h < heightMapMinimum) {
                        heightMapMinimum = h;
                    }
                }
                if (sky) {
                    int light = 15;
                    int y = top + 16 - 1;
                    do {
                        int opacity = opacity(sections, minSection, x, y, z);
                        if (opacity == 0 && light != 15) {
                            opacity = 1;
                        }
                        light -= opacity;
                        if (light > 0) {
                            ExtendedBlockStorage ebs = section(sections, minSection, y);
                            if (ebs != null) {
                                ebs.setExtSkylightValue(x, y & 15, z, light);
                            }
                        }
                        --y;
                    } while (y > minY && light > 0);
                }
            }
        }
        return heightMapMinimum;
    }

    private static ExtendedBlockStorage section(ExtendedBlockStorage[] sections, int minSection, int y) {
        int index = (y >> 4) - minSection;
        return index >= 0 && index < sections.length ? sections[index] : null;
    }

    /** Непрозрачность блока секции; вне секций — воздух */
    static int opacity(ExtendedBlockStorage[] sections, int minSection, int x, int y, int z) {
        ExtendedBlockStorage ebs = section(sections, minSection, y);
        if (ebs == null) {
            return 0;
        }
        return blockAt(ebs, x, y & 15, z).getLightOpacity();
    }

    /** Блок по массивам секции без учёта счётчиков */
    public static Block blockAt(ExtendedBlockStorage ebs, int x, int y, int z) {
        int i = y << 8 | z << 4 | x;
        int id = ebs.getBlockLSBArray()[i] & 255;
        NibbleArray msb = ebs.getBlockMSBArray();
        if (msb != null) {
            id |= msb.get(x, y, z) << 8;
        }
        return Block.getBlockById(id);
    }
}

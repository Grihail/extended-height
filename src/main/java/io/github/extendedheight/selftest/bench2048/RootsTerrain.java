package io.github.extendedheight.selftest.bench2048;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

import io.github.extendedheight.api.gen.SectionWriter;

/**
 * Рельеф мира «корни» по секциям, в стиле будущего G5: чистая функция (сид, cx, sy, cz), без World и общего
 * изменяемого состояния; секция не зависит от соседей. Годится для любого диапазона высот.
 */
public final class RootsTerrain {

    private final RootsDensity density;
    /** Коды блоков секции: массив потока, sample перезаписывает его целиком */
    private final ThreadLocal<byte[]> codesBuffer = ThreadLocal.withInitial(() -> new byte[4096]);

    public RootsTerrain(long seed) {
        this.density = new RootsDensity(seed);
    }

    /** Зона столбца клетки 4×4 с координатами (x >> 2, z >> 2) */
    byte columnZone(int cellX, int cellZ) {
        return density.zones()
            .column(cellX, cellZ);
    }

    /** Дешёвый пропуск заведомо пустой секции; здесь всегда true — пустоту отсекает fillSection */
    public boolean mayContainBlocks(int cx, int sy, int cz) {
        return true;
    }

    /** Заполняет секцию sy колонки (cx, cz); писать можно только в out, воздух не ставится */
    public void fillSection(int cx, int sy, int cz, SectionWriter out) {
        byte[] codes = codesBuffer.get();
        int kind = density.sample(cx, sy, cz, codes);
        if (kind == RootsDensity.ALL_AIR) {
            return;
        }
        if (kind == RootsDensity.ALL_STONE) {
            out.fill(Blocks.stone, 0);
            return;
        }
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int y = 0;
                while (y < 16) {
                    byte code = codes[y << 8 | z << 4 | x];
                    if (code == RootsDensity.AIR) {
                        y++;
                        continue;
                    }
                    // Отрезок одинаковых блоков — одним fillColumn
                    int end = y;
                    while (end < 15 && codes[(end + 1) << 8 | z << 4 | x] == code) {
                        end++;
                    }
                    out.fillColumn(x, z, y, end, block(code), meta(code));
                    y = end + 1;
                }
            }
        }
    }

    static Block block(byte code) {
        switch (code) {
            case RootsDensity.STONE:
                return Blocks.stone;
            case RootsDensity.DIRT:
                return Blocks.dirt;
            case RootsDensity.GRASS:
                return Blocks.grass;
            case RootsDensity.MOSS:
                return Blocks.mossy_cobblestone;
            case RootsDensity.SAND:
                return Blocks.sand;
            case RootsDensity.SANDSTONE:
                return Blocks.sandstone;
            case RootsDensity.SNOW:
                return Blocks.snow;
            case RootsDensity.PODZOL:
            case RootsDensity.COARSE:
                return Blocks.dirt;
            case RootsDensity.MYCELIUM:
                return Blocks.mycelium;
            case RootsDensity.GRAVEL:
                return Blocks.gravel;
            default:
                return Blocks.air;
        }
    }

    /** Мета кода: подзол — земля 2, грубая земля — 1 */
    static int meta(byte code) {
        return code == RootsDensity.PODZOL ? 2 : code == RootsDensity.COARSE ? 1 : 0;
    }
}

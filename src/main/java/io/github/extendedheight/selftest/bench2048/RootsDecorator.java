package io.github.extendedheight.selftest.bench2048;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.util.MathHelper;
import net.minecraft.world.biome.BiomeGenBase;

import io.github.extendedheight.api.gen.DecorationRegion;

/** Украшение «корней» в окне 2×2×2 секции по биомам: без World, случайность — только random() окна */
final class RootsDecorator {

    private static final int NONE = Integer.MIN_VALUE;

    /** Биом каждой зоны (индекс — код RootsZones) */
    static final BiomeGenBase[] BIOMES = new BiomeGenBase[RootsZones.COUNT];
    private static final byte[] ZONE_BY_ID = new byte[256];

    static {
        java.util.Arrays.fill(ZONE_BY_ID, (byte) -1);
        for (int i = 0; i < RootsZones.COUNT; i++) {
            int id = RootsZones.BIOME_IDS[i];
            BiomeGenBase b = BiomeGenBase.getBiome(id);
            // Мутации нет — базовый биом
            BIOMES[i] = b != null ? b : BiomeGenBase.getBiome(id & 127);
            ZONE_BY_ID[id] = (byte) i;
        }
    }

    // Мета брёвен и листвы: log/leaves — дуб, ель, берёза, джунгли; log2/leaves2 — акация, тёмный дуб
    private static final int OAK = 0, SPRUCE = 1, BIRCH = 2, JUNGLE = 3, ACACIA = 0, DARK_OAK = 1;
    // Мета лианы по стороне опоры: опора на +x, −x, +z, −z
    private static final int VINE_PX = 8, VINE_NX = 2, VINE_PZ = 1, VINE_NZ = 4;
    // Мета огромного гриба: ножка и шляпка со всех сторон
    private static final int STEM = 10, CAP = 14;
    // Доля попыток дерева, которые идут в дело, по зонам (порядок кодов RootsZones)
    private static final int[] TREE_CHANCE = { 6, 4, 100, 35, 100, 100, 100, 90, 75, 100, 100, 20, 70, 4, 0, 55, 100,
        60, 22, 35, 30, 0, 0, 0, 0, 0, 0 };

    private RootsDecorator() {}

    static byte zoneOf(BiomeGenBase b) {
        return b == null ? -1 : ZONE_BY_ID[b.biomeID & 255];
    }

    /** Биом в точке для IBiomeAtProvider: зона столбца, сдвинутая полосой высоты; null — не наш биом */
    static BiomeGenBase biomeAt(BiomeGenBase column, int x, int y, int z) {
        byte c = zoneOf(column);
        return c < 0 ? null : BIOMES[RootsZones.at(c, x, y, z)];
    }

    private static byte zone(DecorationRegion r, int x, int y, int z) {
        byte c = zoneOf(r.getBiome(x, z));
        return c < 0 ? RootsZones.PLAINS : RootsZones.at(c, x, y, z);
    }

    /** Окно: фичи в середине x0..x0+15 × y0..y0+15 × z0..z0+15, выступают не дальше 8 блоков */
    static void decorate(DecorationRegion r) {
        Random rand = r.random();
        int x0 = r.originX(), y0 = r.originY(), z0 = r.originZ();
        byte mid = zone(r, x0 + 8, y0 + 8, z0 + 8);
        minerals(r, rand, x0, y0, z0, mid);
        int lakes;
        switch (mid) {
            case RootsZones.RIVER:
            case RootsZones.FROZEN_RIVER:
                lakes = 3;
                break;
            case RootsZones.SWAMP:
                lakes = 2;
                break;
            case RootsZones.BEACH:
            case RootsZones.COLD_BEACH:
            case RootsZones.STONE_BEACH:
            case RootsZones.MUSHROOM_SHORE:
                lakes = 1;
                break;
            default:
                lakes = rand.nextInt(4) == 0 ? 1 : 0;
        }
        for (int n = 0; n < lakes; n++) {
            lake(r, rand, x0, y0, z0);
        }
        trees(r, rand, x0, y0, z0);
        plants(r, rand, x0, y0, z0);
        mushrooms(r, rand, x0, y0, z0);
        // Лианы на стенах — во влажных зонах: зона по центру окна
        if (mid == RootsZones.JUNGLE || mid == RootsZones.JUNGLE_EDGE
            || mid == RootsZones.SWAMP
            || mid == RootsZones.ROOFED) {
            vines(r, rand, x0, y0, z0);
        }
        glowstone(r, rand, x0, y0, z0);
    }

    // ---- руды и карманы ----

    private static void minerals(DecorationRegion r, Random rand, int x0, int y0, int z0, byte mid) {
        int cy = y0 + 8;
        // Карман земли или гравия: одна попытка на окно
        veins(r, rand, x0, y0, z0, 1, 20, rand.nextInt(2) == 0 ? Blocks.dirt : Blocks.gravel);
        if (cy > -320) {
            veins(r, rand, x0, y0, z0, 2, 14, Blocks.coal_ore);
        }
        if (cy < 448) {
            veins(r, rand, x0, y0, z0, 2, 8, Blocks.iron_ore);
        }
        if (cy < 0) {
            veins(r, rand, x0, y0, z0, 1, 8, Blocks.gold_ore);
        }
        if (cy < -384) {
            veins(r, rand, x0, y0, z0, 3, 7, Blocks.redstone_ore);
        }
        if (cy > -832 && cy < -256 && rand.nextInt(2) == 0) {
            veins(r, rand, x0, y0, z0, 1, 6, Blocks.lapis_ore);
        }
        if (cy < -640 && rand.nextInt(3) != 0) {
            veins(r, rand, x0, y0, z0, 1, 7, Blocks.diamond_ore);
        }
        if (mid == RootsZones.HILLS || mid == RootsZones.HILLS_PLUS || mid == RootsZones.STONE_BEACH) {
            // Горы: изумруды поштучно и камень с чешуйницей
            for (int n = 0; n < 3; n++) {
                int x = x0 + rand.nextInt(16), y = y0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
                if (r.getBlock(x, y, z) == Blocks.stone) {
                    r.setBlock(x, y, z, Blocks.emerald_ore, 0);
                }
            }
            veins(r, rand, x0, y0, z0, 2, 8, Blocks.monster_egg);
        }
    }

    private static void veins(DecorationRegion r, Random rand, int x0, int y0, int z0, int count, int size, Block ore) {
        for (int n = 0; n < count; n++) {
            int x = x0 + rand.nextInt(16), y = y0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            // Жила начинается только в камне: в воздухе попытка ничего не стоит
            if (r.getBlock(x, y, z) == Blocks.stone) {
                vein(r, rand, x, y, z, size, ore);
            }
        }
    }

    /** Жила как WorldGenMinable: цепочка шаров вдоль отрезка, заменяет только камень */
    private static void vein(DecorationRegion r, Random rand, int x, int y, int z, int size, Block ore) {
        float f = rand.nextFloat() * (float) Math.PI;
        double sx = MathHelper.sin(f) * size / 8.0F, sz = MathHelper.cos(f) * size / 8.0F;
        double xa = x + sx, xb = x - sx, za = z + sz, zb = z - sz;
        double ya = y + rand.nextInt(3) - 2, yb = y + rand.nextInt(3) - 2;
        for (int l = 0; l <= size; l++) {
            double cx = xa + (xb - xa) * l / size, cy = ya + (yb - ya) * l / size, cz = za + (zb - za) * l / size;
            double s = rand.nextDouble() * size / 16.0;
            double rad = ((MathHelper.sin(l * (float) Math.PI / size) + 1.0F) * s + 1.0) / 2.0;
            int ix0 = MathHelper.floor_double(cx - rad), ix1 = MathHelper.floor_double(cx + rad);
            int iy0 = MathHelper.floor_double(cy - rad), iy1 = MathHelper.floor_double(cy + rad);
            int iz0 = MathHelper.floor_double(cz - rad), iz1 = MathHelper.floor_double(cz + rad);
            for (int i = ix0; i <= ix1; i++) {
                double dx = (i + 0.5 - cx) / rad;
                if (dx * dx >= 1.0) continue;
                for (int j = iy0; j <= iy1; j++) {
                    double dy = (j + 0.5 - cy) / rad;
                    if (dx * dx + dy * dy >= 1.0) continue;
                    for (int k = iz0; k <= iz1; k++) {
                        double dz = (k + 0.5 - cz) / rad;
                        if (dx * dx + dy * dy + dz * dz < 1.0 && r.getBlock(i, j, k) == Blocks.stone) {
                            r.setBlock(i, j, k, ore, 0);
                        }
                    }
                }
            }
        }
    }

    // ---- озёра ----

    /** Озеро как WorldGenLakes: чаша 16×8×16 под поверхностью, только если стенки и дно целы */
    private static void lake(DecorationRegion r, Random rand, int x0, int y0, int z0) {
        int px = x0 + rand.nextInt(16), pz = z0 + rand.nextInt(16);
        int g = NONE;
        boolean airAbove = r.isAir(px, y0 + 16, pz);
        for (int y = y0 + 15; y >= y0; y--) {
            Block b = r.getBlock(px, y, pz);
            if (airAbove && b.getMaterial()
                .isSolid()) {
                g = y;
                break;
            }
            airAbove = b == Blocks.air;
        }
        if (g == NONE) {
            return;
        }
        Block ground = r.getBlock(px, g, pz);
        byte zone = zone(r, px, g, pz);
        boolean wet = zone == RootsZones.RIVER || zone == RootsZones.FROZEN_RIVER
            || zone == RootsZones.SWAMP
            || zone == RootsZones.BEACH
            || zone == RootsZones.COLD_BEACH
            || zone == RootsZones.STONE_BEACH;
        Block liquid;
        if (isSoil(ground) || wet && ground == Blocks.stone) {
            liquid = !wet && rand.nextInt(24) == 0 ? Blocks.lava : Blocks.water;
        } else if (ground == Blocks.stone && rand.nextInt(3) == 0) {
            // Дно пещеры: лава только глубоко и через раз — свет лавы дорог
            liquid = g < -256 && rand.nextInt(2) == 0 ? Blocks.lava : Blocks.water;
        } else {
            return;
        }
        // Быстрый отсев тонких уступов: под центром нужна толща в 4 блока
        for (int d = 1; d <= 4; d++) {
            if (!r.getBlock(px, g - d, pz)
                .getMaterial()
                .isSolid()) {
                return;
            }
        }
        int bx = px - 8, by = g - 4, bz = pz - 8;
        boolean[] blob = new boolean[2048];
        int count = rand.nextInt(4) + 4;
        for (int n = 0; n < count; n++) {
            double w = rand.nextDouble() * 6 + 3, h = rand.nextDouble() * 4 + 2, d = rand.nextDouble() * 6 + 3;
            double cx = rand.nextDouble() * (16 - w - 2) + 1 + w / 2, cy = rand.nextDouble() * (8 - h - 4) + 2 + h / 2;
            double cz = rand.nextDouble() * (16 - d - 2) + 1 + d / 2;
            for (int i = 1; i < 15; i++) {
                for (int k = 1; k < 15; k++) {
                    for (int j = 1; j < 7; j++) {
                        double fx = (i - cx) / (w / 2), fy = (j - cy) / (h / 2), fz = (k - cz) / (d / 2);
                        if (fx * fx + fy * fy + fz * fz < 1) {
                            blob[(i * 16 + k) * 8 + j] = true;
                        }
                    }
                }
            }
        }
        // Проверка: над водой нет жидкости, ниже уровня — только твёрдое
        for (int i = 0; i < 16; i++) {
            for (int k = 0; k < 16; k++) {
                for (int j = 0; j < 8; j++) {
                    if (edge(blob, i, k, j)) {
                        Block b = r.getBlock(bx + i, by + j, bz + k);
                        Material m = b.getMaterial();
                        if (j >= 4 && m.isLiquid() || j < 4 && !m.isSolid() && b != liquid) {
                            return;
                        }
                    }
                }
            }
        }
        boolean water = liquid == Blocks.water;
        boolean frozen = water && RootsZones.cold(zone);
        for (int i = 0; i < 16; i++) {
            for (int k = 0; k < 16; k++) {
                for (int j = 0; j < 8; j++) {
                    if (blob[(i * 16 + k) * 8 + j]) {
                        Block b = j >= 4 ? Blocks.air : frozen && j == 3 ? Blocks.ice : liquid;
                        r.setBlock(bx + i, by + j, bz + k, b, 0);
                    }
                }
            }
        }
        for (int i = 0; i < 16; i++) {
            for (int k = 0; k < 16; k++) {
                for (int j = 0; j < 8; j++) {
                    int x = bx + i, y = by + j, z = bz + k;
                    if (j >= 4 && blob[(i * 16 + k) * 8 + j] && r.getBlock(x, y - 1, z) == Blocks.dirt) {
                        // Открытая земля по краю чаши зарастает
                        r.setBlock(x, y - 1, z, zone == RootsZones.MUSHROOM ? Blocks.mycelium : Blocks.grass, 0);
                    }
                    if (!edge(blob, i, k, j)) {
                        continue;
                    }
                    Block b = r.getBlock(x, y, z);
                    if (!water) {
                        // Стенки лавового озера — камень
                        if ((j < 4 || rand.nextInt(2) == 0) && b.getMaterial()
                            .isSolid()) {
                            r.setBlock(x, y, z, Blocks.stone, 0);
                        }
                    } else if (j < 4 && (b == Blocks.grass || b == Blocks.dirt || b == Blocks.mycelium)) {
                        bank(r, rand, x, y, z, zone);
                    }
                }
            }
        }
        if (water && !frozen) {
            // Тростник по берегу, на болоте — кувшинки
            for (int n = 0; n < 10; n++) {
                reeds(r, rand, bx + rand.nextInt(16), by + 3, bz + rand.nextInt(16));
            }
            if (zone == RootsZones.SWAMP) {
                for (int i = 0; i < 16; i++) {
                    for (int k = 0; k < 16; k++) {
                        if (blob[(i * 16 + k) * 8 + 3] && rand.nextInt(6) == 0 && r.isAir(bx + i, by + 4, bz + k)) {
                            r.setBlock(bx + i, by + 4, bz + k, Blocks.waterlily, 0);
                        }
                    }
                }
            }
        }
    }

    /** Берег и дно водоёма по зоне: песок, глина, гравий; песок и гравий — только с опорой */
    private static void bank(DecorationRegion r, Random rand, int x, int y, int z, byte zone) {
        Block bank;
        int roll = rand.nextInt(8);
        if (RootsZones.cold(zone)) {
            return;
        } else if (zone == RootsZones.SWAMP) {
            bank = roll < 3 ? Blocks.clay : null;
        } else if (zone == RootsZones.HILLS || zone == RootsZones.HILLS_PLUS || zone == RootsZones.STONE_BEACH) {
            bank = roll < 4 ? Blocks.gravel : null;
        } else {
            bank = roll == 0 ? Blocks.clay : roll == 1 ? Blocks.gravel : Blocks.sand;
        }
        if (bank != null && (bank == Blocks.clay || r.getBlock(x, y - 1, z)
            .getMaterial()
            .isSolid())) {
            r.setBlock(x, y, z, bank, 0);
        }
    }

    private static boolean edge(boolean[] blob, int i, int k, int j) {
        if (blob[(i * 16 + k) * 8 + j]) {
            return false;
        }
        return i < 15 && blob[((i + 1) * 16 + k) * 8 + j] || i > 0 && blob[((i - 1) * 16 + k) * 8 + j]
            || k < 15 && blob[(i * 16 + k + 1) * 8 + j]
            || k > 0 && blob[(i * 16 + k - 1) * 8 + j]
            || j < 7 && blob[(i * 16 + k) * 8 + j + 1]
            || j > 0 && blob[(i * 16 + k) * 8 + j - 1];
    }

    /** Тростник на почве (x, y, z) у воды */
    private static void reeds(DecorationRegion r, Random rand, int x, int y, int z) {
        Block b = r.getBlock(x, y, z);
        if (b != Blocks.grass && b != Blocks.dirt && b != Blocks.sand || !r.isAir(x, y + 1, z)) {
            return;
        }
        if (r.getBlock(x + 1, y, z) != Blocks.water && r.getBlock(x - 1, y, z) != Blocks.water
            && r.getBlock(x, y, z + 1) != Blocks.water
            && r.getBlock(x, y, z - 1) != Blocks.water) {
            return;
        }
        int h = 1 + rand.nextInt(3);
        for (int dy = 1; dy <= h && r.isAir(x, y + dy, z); dy++) {
            r.setBlock(x, y + dy, z, Blocks.reeds, 0);
        }
    }

    // ---- деревья ----

    private static void trees(DecorationRegion r, Random rand, int x0, int y0, int z0) {
        int yMax = y0 + 23;
        for (int n = 0; n < 3; n++) {
            int x = x0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            int roll = rand.nextInt(100), chance = rand.nextInt(100);
            int g = ground(r, x, y0, y0 + 15, z);
            if (g == NONE) {
                continue;
            }
            Block soil = r.getBlock(x, g, z);
            byte zone = zone(r, x, g, z);
            if (soil == Blocks.sand || chance >= TREE_CHANCE[zone]) {
                continue;
            }
            if (soil == Blocks.mycelium && zone != RootsZones.MUSHROOM) {
                continue;
            }
            boolean snow = RootsZones.cold(zone);
            switch (zone) {
                case RootsZones.PLAINS:
                case RootsZones.SUNFLOWER:
                    if (roll < 20) {
                        bigOak(r, rand, x, g, z, yMax);
                    } else {
                        tree(r, rand, x, g, z, yMax, Blocks.log, OAK, Blocks.leaves, OAK, 4 + rand.nextInt(2));
                    }
                    break;
                case RootsZones.FOREST:
                case RootsZones.FLOWER_FOREST:
                    if (roll < 12) {
                        bigOak(r, rand, x, g, z, yMax);
                    } else if (roll < 35) {
                        tree(r, rand, x, g, z, yMax, Blocks.log, BIRCH, Blocks.leaves, BIRCH, 5 + rand.nextInt(3));
                    } else {
                        tree(r, rand, x, g, z, yMax, Blocks.log, OAK, Blocks.leaves, OAK, 4 + rand.nextInt(3));
                    }
                    break;
                case RootsZones.BIRCH:
                    tree(r, rand, x, g, z, yMax, Blocks.log, BIRCH, Blocks.leaves, BIRCH, 5 + rand.nextInt(3));
                    break;
                case RootsZones.TALL_BIRCH:
                    tree(r, rand, x, g, z, yMax, Blocks.log, BIRCH, Blocks.leaves, BIRCH, 8 + rand.nextInt(5));
                    break;
                case RootsZones.ROOFED:
                    if (roll < 65) {
                        darkOak(r, rand, x, g, z, yMax);
                    } else if (roll < 80) {
                        hugeMushroom(r, rand, x, g, z, yMax);
                    } else {
                        tree(r, rand, x, g, z, yMax, Blocks.log, BIRCH, Blocks.leaves, BIRCH, 5 + rand.nextInt(3));
                    }
                    break;
                case RootsZones.TAIGA:
                case RootsZones.COLD_TAIGA:
                case RootsZones.ICE_PLAINS:
                    if (roll < 35) {
                        pine(r, rand, x, g, z, yMax, snow);
                    } else {
                        spruce(r, rand, x, g, z, yMax, snow);
                    }
                    break;
                case RootsZones.MEGA_TAIGA:
                case RootsZones.MEGA_SPRUCE:
                    if (roll < (zone == RootsZones.MEGA_SPRUCE ? 55 : 35)) {
                        megaSpruce(r, rand, x, g, z, yMax);
                    } else {
                        spruce(r, rand, x, g, z, yMax, false);
                    }
                    break;
                case RootsZones.HILLS:
                case RootsZones.HILLS_PLUS:
                    if (roll < (zone == RootsZones.HILLS_PLUS ? 80 : 40)) {
                        spruce(r, rand, x, g, z, yMax, false);
                    } else {
                        tree(r, rand, x, g, z, yMax, Blocks.log, OAK, Blocks.leaves, OAK, 4 + rand.nextInt(2));
                    }
                    break;
                case RootsZones.SWAMP:
                    swampOak(r, rand, x, g, z, yMax);
                    break;
                case RootsZones.JUNGLE:
                    if (roll < 35) {
                        bigJungle(r, rand, x, g, z, yMax);
                    } else if (roll < 65) {
                        bush(r, rand, x, g, z);
                    } else {
                        jungleTree(r, rand, x, g, z, yMax);
                    }
                    break;
                case RootsZones.JUNGLE_EDGE:
                    if (roll < 60) {
                        bush(r, rand, x, g, z);
                    } else {
                        jungleTree(r, rand, x, g, z, yMax);
                    }
                    break;
                case RootsZones.SAVANNA:
                case RootsZones.SAVANNA_PLATEAU:
                    if (roll < 80) {
                        acacia(r, rand, x, g, z, yMax);
                    } else {
                        tree(r, rand, x, g, z, yMax, Blocks.log, OAK, Blocks.leaves, OAK, 4 + rand.nextInt(2));
                    }
                    break;
                case RootsZones.MUSHROOM:
                    hugeMushroom(r, rand, x, g, z, yMax);
                    break;
                default:
                    break;
            }
        }
    }

    /** Ствол свободен: dy 1..h над (x, g, z) — воздух */
    private static boolean clear(DecorationRegion r, int x, int g, int z, int h) {
        for (int dy = 1; dy <= h; dy++) {
            if (!r.isAir(x, g + dy, z)) {
                return false;
            }
        }
        return true;
    }

    /** То же для ствола 2×2 с углом (x, z); под стволом — твёрдое */
    private static boolean clear2(DecorationRegion r, int x, int g, int z, int h) {
        for (int i = 0; i < 2; i++) {
            for (int k = 0; k < 2; k++) {
                if (!r.getBlock(x + i, g, z + k)
                    .getMaterial()
                    .isSolid() || !clear(r, x + i, g, z + k, h)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void leaf(DecorationRegion r, int x, int y, int z, Block leaves, int meta) {
        if (r.isAir(x, y, z)) {
            r.setBlock(x, y, z, leaves, meta);
        }
    }

    private static void trunk(DecorationRegion r, int x, int g, int z, int h, Block log, int meta) {
        r.setBlock(x, g, z, Blocks.dirt, 0);
        for (int dy = 1; dy <= h; dy++) {
            r.setBlock(x, g + dy, z, log, meta);
        }
    }

    /** Обычное дерево: ствол и шапка 5×5 / 3×3, как WorldGenTrees */
    private static boolean tree(DecorationRegion r, Random rand, int x, int g, int z, int yMax, Block log, int logMeta,
        Block leaves, int leafMeta, int height) {
        if (g + height + 1 > yMax || !clear(r, x, g, z, height + 1)) {
            return false;
        }
        for (int dy = height - 2; dy <= height + 1; dy++) {
            int rad = dy < height ? 2 : 1;
            for (int dx = -rad; dx <= rad; dx++) {
                for (int dz = -rad; dz <= rad; dz++) {
                    if (Math.abs(dx) == rad && Math.abs(dz) == rad && (dy == height + 1 || rand.nextInt(2) == 0)) {
                        continue;
                    }
                    leaf(r, x + dx, g + dy, z + dz, leaves, leafMeta);
                }
            }
        }
        trunk(r, x, g, z, height, log, logMeta);
        return true;
    }

    /** Большой дуб: высокий ствол, широкая крона-шар, пара сучьев */
    private static void bigOak(DecorationRegion r, Random rand, int x, int g, int z, int yMax) {
        int height = 7 + rand.nextInt(4);
        if (g + height + 2 > yMax || !clear(r, x, g, z, height)) {
            return;
        }
        int cy = g + height;
        for (int dy = -3; dy <= 2; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    double e = dx * dx + dz * dz + dy * dy * 1.6;
                    if (e <= 10.5 - rand.nextInt(3)) {
                        leaf(r, x + dx, cy + dy, z + dz, Blocks.leaves, OAK);
                    }
                }
            }
        }
        for (int n = 0; n < 2; n++) {
            int dir = rand.nextInt(4), by = cy - 1 - rand.nextInt(2);
            int sx = dir == 0 ? 1 : dir == 1 ? -1 : 0, sz = dir == 2 ? 1 : dir == 3 ? -1 : 0;
            for (int s = 1; s <= 2; s++) {
                r.setBlock(x + sx * s, by, z + sz * s, Blocks.log, OAK | (sx != 0 ? 4 : 8));
            }
        }
        trunk(r, x, g, z, height, Blocks.log, OAK);
    }

    /** Болотный дуб: низкий, широкая крона, лианы с листвы */
    private static void swampOak(DecorationRegion r, Random rand, int x, int g, int z, int yMax) {
        int height = 5 + rand.nextInt(2);
        if (g + height + 1 > yMax || !clear(r, x, g, z, height)) {
            return;
        }
        for (int dy = height - 3; dy <= height + 1; dy++) {
            int rad = dy <= height - 1 ? 3 : dy == height ? 2 : 1;
            for (int dx = -rad; dx <= rad; dx++) {
                for (int dz = -rad; dz <= rad; dz++) {
                    if (Math.abs(dx) == rad && Math.abs(dz) == rad && rand.nextInt(2) == 0) {
                        continue;
                    }
                    leaf(r, x + dx, g + dy, z + dz, Blocks.leaves, OAK);
                }
            }
        }
        trunk(r, x, g, z, height, Blocks.log, OAK);
        int y = g + height - 3;
        for (int n = 0; n < 10; n++) {
            int vx = x + rand.nextInt(9) - 4, vz = z + rand.nextInt(9) - 4;
            hangFromLeaves(r, rand, vx, y, vz);
        }
    }

    /** Ель: ярусы хвои конусом, на холоде — снег на верхних листьях */
    private static void spruce(DecorationRegion r, Random rand, int x, int g, int z, int yMax, boolean snow) {
        int height = 6 + rand.nextInt(4);
        if (g + height + 2 > yMax || !clear(r, x, g, z, height + 1)) {
            return;
        }
        boolean[] covered = new boolean[49];
        for (int dy = height + 1; dy >= 2; dy--) {
            int k = height + 1 - dy;
            int rad = Math.min(3, (k + 1) / 2);
            if (k % 3 == 2 && rad > 1) {
                rad--;
            }
            cone(r, x, g + dy, z, rad, dy <= height, snow, covered);
        }
        trunk(r, x, g, z, height, Blocks.log, SPRUCE);
    }

    /** Сосна (тайга): высокий голый ствол, хвоя только наверху */
    private static void pine(DecorationRegion r, Random rand, int x, int g, int z, int yMax, boolean snow) {
        int height = 7 + rand.nextInt(3);
        if (g + height + 2 > yMax || !clear(r, x, g, z, height + 1)) {
            return;
        }
        boolean[] covered = new boolean[49];
        for (int dy = height + 1; dy >= height - 3; dy--) {
            int k = height + 1 - dy;
            cone(r, x, g + dy, z, k == 0 ? 0 : k < 3 ? 1 : 2, dy <= height, snow, covered);
        }
        trunk(r, x, g, z, height, Blocks.log, SPRUCE);
    }

    /** Ярус хвои радиуса rad; covered — столбики, где верх уже есть (туда снег не кладём) */
    private static void cone(DecorationRegion r, int x, int y, int z, int rad, boolean trunkHere, boolean snow,
        boolean[] covered) {
        for (int dx = -rad; dx <= rad; dx++) {
            for (int dz = -rad; dz <= rad; dz++) {
                if (dx * dx + dz * dz > rad * rad + 1 || dx == 0 && dz == 0 && trunkHere
                    || !r.isAir(x + dx, y, z + dz)) {
                    continue;
                }
                r.setBlock(x + dx, y, z + dz, Blocks.leaves, SPRUCE);
                int c = (dx + 3) * 7 + dz + 3;
                if (!covered[c]) {
                    covered[c] = true;
                    if (snow && r.isAir(x + dx, y + 1, z + dz)) {
                        r.setBlock(x + dx, y + 1, z + dz, Blocks.snow_layer, 0);
                    }
                }
            }
        }
    }

    /** Большая ель: ствол 2×2, длинный конус хвои, подзол вокруг */
    private static void megaSpruce(DecorationRegion r, Random rand, int x, int g, int z, int yMax) {
        int height = 12 + rand.nextInt(5);
        if (g + height + 2 > yMax || !clear2(r, x, g, z, height)) {
            return;
        }
        int crown = height / 2 + rand.nextInt(3);
        for (int dy = height + 1; dy >= height + 1 - crown; dy--) {
            int k = height + 1 - dy;
            double rad = Math.min(4.5, 0.5 + k * 0.45) - (k % 3 == 2 ? 0.8 : 0);
            for (int dx = -4; dx <= 5; dx++) {
                for (int dz = -4; dz <= 5; dz++) {
                    double ex = dx - 0.5, ez = dz - 0.5;
                    if (ex * ex + ez * ez <= rad * rad) {
                        leaf(r, x + dx, g + dy, z + dz, Blocks.leaves, SPRUCE);
                    }
                }
            }
        }
        for (int i = 0; i < 2; i++) {
            for (int k = 0; k < 2; k++) {
                trunk(r, x + i, g, z + k, height, Blocks.log, SPRUCE);
            }
        }
        // Подзол под кроной
        for (int dx = -2; dx <= 3; dx++) {
            for (int dz = -2; dz <= 3; dz++) {
                int px = x + dx, pz = z + dz;
                Block b = r.getBlock(px, g, pz);
                if ((b == Blocks.grass || b == Blocks.dirt) && r.isAir(px, g + 1, pz) && rand.nextInt(3) != 0) {
                    r.setBlock(px, g, pz, Blocks.dirt, 2);
                }
            }
        }
    }

    /** Тёмный дуб: ствол 2×2, плоская широкая крона */
    private static void darkOak(DecorationRegion r, Random rand, int x, int g, int z, int yMax) {
        int height = 6 + rand.nextInt(3);
        if (g + height + 2 > yMax || !clear2(r, x, g, z, height)) {
            return;
        }
        int top = g + height;
        for (int dy = -1; dy <= 1; dy++) {
            int rad = dy == 1 ? 2 : dy == 0 ? 4 : 3;
            for (int dx = -rad; dx <= rad + 1; dx++) {
                for (int dz = -rad; dz <= rad + 1; dz++) {
                    double ex = dx - 0.5, ez = dz - 0.5;
                    if (ex * ex + ez * ez <= rad * rad + 0.5 - rand.nextInt(2)) {
                        leaf(r, x + dx, top + dy, z + dz, Blocks.leaves2, DARK_OAK);
                    }
                }
            }
        }
        for (int i = 0; i < 2; i++) {
            for (int k = 0; k < 2; k++) {
                trunk(r, x + i, g, z + k, height, Blocks.log2, DARK_OAK);
            }
        }
    }

    /** Акация: ствол с изгибом вбок, плоская крона */
    private static void acacia(DecorationRegion r, Random rand, int x, int g, int z, int yMax) {
        int straight = 2 + rand.nextInt(2), bend = 2 + rand.nextInt(2);
        int dir = rand.nextInt(4);
        int sx = dir == 0 ? 1 : dir == 1 ? -1 : 0, sz = dir == 2 ? 1 : dir == 3 ? -1 : 0;
        int topY = g + straight + bend;
        if (topY + 2 > yMax || !clear(r, x, g, z, straight + 1)) {
            return;
        }
        r.setBlock(x, g, z, Blocks.dirt, 0);
        for (int dy = 1; dy <= straight; dy++) {
            r.setBlock(x, g + dy, z, Blocks.log2, ACACIA);
        }
        int tx = x, tz = z;
        for (int s = 1; s <= bend; s++) {
            tx += sx;
            tz += sz;
            if (!r.isAir(tx, g + straight + s, tz)) {
                return;
            }
            r.setBlock(tx, g + straight + s, tz, Blocks.log2, ACACIA);
        }
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                if (Math.abs(dx) == 3 && Math.abs(dz) == 3) continue;
                leaf(r, tx + dx, topY + 1, tz + dz, Blocks.leaves2, ACACIA);
                if (Math.abs(dx) <= 1 && Math.abs(dz) <= 1) {
                    leaf(r, tx + dx, topY + 2, tz + dz, Blocks.leaves2, ACACIA);
                }
            }
        }
    }

    /** Огромный гриб: бурый — плоская шляпка, красный — купол */
    private static void hugeMushroom(DecorationRegion r, Random rand, int x, int g, int z, int yMax) {
        boolean red = rand.nextInt(2) == 0;
        Block block = red ? Blocks.red_mushroom_block : Blocks.brown_mushroom_block;
        int height = 4 + rand.nextInt(3);
        if (g + height + 1 > yMax || !clear(r, x, g, z, height + 1)) {
            return;
        }
        for (int dy = 1; dy <= height; dy++) {
            r.setBlock(x, g + dy, z, block, STEM);
        }
        int top = g + height + 1;
        if (red) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    capBlock(r, x + dx, top, z + dz, block);
                }
            }
            for (int dy = 1; dy <= 3; dy++) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        if ((Math.abs(dx) == 2 || Math.abs(dz) == 2) && !(Math.abs(dx) == 2 && Math.abs(dz) == 2)) {
                            capBlock(r, x + dx, top - dy, z + dz, block);
                        }
                    }
                }
            }
        } else {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (Math.abs(dx) != 3 || Math.abs(dz) != 3) {
                        capBlock(r, x + dx, top, z + dz, block);
                    }
                }
            }
        }
    }

    private static void capBlock(DecorationRegion r, int x, int y, int z, Block block) {
        if (r.isAir(x, y, z)) {
            r.setBlock(x, y, z, block, CAP);
        }
    }

    /** Большое дерево джунглей: ствол 2×2, широкая крона, сук, лианы на стволе и с кроны */
    private static void bigJungle(DecorationRegion r, Random rand, int x, int g, int z, int yMax) {
        int height = 10 + rand.nextInt(6);
        if (g + height + 2 > yMax || !clear2(r, x, g, z, height)) {
            return;
        }
        int top = g + height;
        for (int dy = -2; dy <= 1; dy++) {
            int rad = dy <= -1 ? 4 : dy == 0 ? 3 : 2;
            for (int dx = -rad; dx <= rad + 1; dx++) {
                for (int dz = -rad; dz <= rad + 1; dz++) {
                    double ex = dx - 0.5, ez = dz - 0.5;
                    if (ex * ex + ez * ez <= rad * rad + 0.5 - rand.nextInt(2)) {
                        leaf(r, x + dx, top + dy, z + dz, Blocks.leaves, JUNGLE);
                    }
                }
            }
        }
        // Сук с шапкой листвы
        int by = g + height / 2 + rand.nextInt(3), dir = rand.nextInt(4);
        int sx = dir == 0 ? 1 : dir == 1 ? -1 : 0, sz = dir == 2 ? 1 : dir == 3 ? -1 : 0;
        int ox = sx > 0 ? x + 1 : x, oz = sz > 0 ? z + 1 : z;
        for (int s = 1; s <= 3; s++) {
            r.setBlock(ox + sx * s, by + (s == 3 ? 1 : 0), oz + sz * s, Blocks.log, JUNGLE | (sx != 0 ? 4 : 8));
        }
        int lx = ox + sx * 3, lz = oz + sz * 3;
        for (int dy = 1; dy <= 2; dy++) {
            int rad = 3 - dy;
            for (int dx = -rad; dx <= rad; dx++) {
                for (int dz = -rad; dz <= rad; dz++) {
                    if (dx * dx + dz * dz <= rad * rad + 1) {
                        leaf(r, lx + dx, by + dy, lz + dz, Blocks.leaves, JUNGLE);
                    }
                }
            }
        }
        for (int i = 0; i < 2; i++) {
            for (int k = 0; k < 2; k++) {
                trunk(r, x + i, g, z + k, height, Blocks.log, JUNGLE);
            }
        }
        for (int dy = 1; dy <= height; dy++) {
            int y = g + dy;
            vine(r, rand, x - 1, y, z, VINE_PX, 3);
            vine(r, rand, x - 1, y, z + 1, VINE_PX, 3);
            vine(r, rand, x + 2, y, z, VINE_NX, 3);
            vine(r, rand, x + 2, y, z + 1, VINE_NX, 3);
            vine(r, rand, x, y, z - 1, VINE_PZ, 3);
            vine(r, rand, x + 1, y, z - 1, VINE_PZ, 3);
            vine(r, rand, x, y, z + 2, VINE_NZ, 3);
            vine(r, rand, x + 1, y, z + 2, VINE_NZ, 3);
        }
        // Лианы свисают с нижнего яруса кроны
        for (int n = 0; n < 14; n++) {
            hangFromLeaves(r, rand, x + rand.nextInt(11) - 5, top - 2, z + rand.nextInt(11) - 5);
        }
    }

    /** Малое дерево джунглей: лианы и какао на стволе */
    private static void jungleTree(DecorationRegion r, Random rand, int x, int g, int z, int yMax) {
        int height = 5 + rand.nextInt(4);
        if (!tree(r, rand, x, g, z, yMax, Blocks.log, JUNGLE, Blocks.leaves, JUNGLE, height)) {
            return;
        }
        for (int dy = 1; dy <= height; dy++) {
            int y = g + dy;
            vine(r, rand, x - 1, y, z, VINE_PX, 2);
            vine(r, rand, x + 1, y, z, VINE_NX, 2);
            vine(r, rand, x, y, z - 1, VINE_PZ, 2);
            vine(r, rand, x, y, z + 1, VINE_NZ, 2);
        }
        // Какао: стручок смотрит на бревно (направление 0..3), возраст в битах 2..3
        for (int dy = 2; dy <= height - 2; dy++) {
            if (rand.nextInt(3) != 0) {
                continue;
            }
            int dir = rand.nextInt(4), age = rand.nextInt(3);
            int px = x - (dir == 3 ? 1 : dir == 1 ? -1 : 0), pz = z - (dir == 0 ? 1 : dir == 2 ? -1 : 0);
            if (r.isAir(px, g + dy, pz) || r.getBlock(px, g + dy, pz) == Blocks.vine) {
                r.setBlock(px, g + dy, pz, Blocks.cocoa, age << 2 | dir);
            }
        }
    }

    /** Куст джунглей: бревно и шапка листвы */
    private static void bush(DecorationRegion r, Random rand, int x, int g, int z) {
        if (!r.isAir(x, g + 1, z)) {
            return;
        }
        r.setBlock(x, g + 1, z, Blocks.log, JUNGLE);
        for (int dy = 1; dy <= 3; dy++) {
            int rad = 3 - dy;
            for (int dx = -rad; dx <= rad; dx++) {
                for (int dz = -rad; dz <= rad; dz++) {
                    if (Math.abs(dx) != rad || Math.abs(dz) != rad || rand.nextInt(2) == 0) {
                        leaf(r, x + dx, g + dy, z + dz, Blocks.leaves, OAK);
                    }
                }
            }
        }
    }

    /** Лиана с вероятностью (odds−1)/odds, если клетка свободна */
    private static void vine(DecorationRegion r, Random rand, int x, int y, int z, int meta, int odds) {
        if (rand.nextInt(odds) > 0 && r.isAir(x, y, z)) {
            r.setBlock(x, y, z, Blocks.vine, meta);
        }
    }

    /** Свисающая лиана у листвы рядом с (x, y, z) */
    private static void hangFromLeaves(DecorationRegion r, Random rand, int x, int y, int z) {
        if (!r.isAir(x, y, z)) {
            return;
        }
        int meta = isLeaves(r.getBlock(x + 1, y, z)) ? VINE_PX
            : isLeaves(r.getBlock(x - 1, y, z)) ? VINE_NX
                : isLeaves(r.getBlock(x, y, z + 1)) ? VINE_PZ : isLeaves(r.getBlock(x, y, z - 1)) ? VINE_NZ : 0;
        if (meta != 0) {
            hang(r, x, y, z, meta, 2 + rand.nextInt(5));
        }
    }

    private static boolean isLeaves(Block b) {
        return b == Blocks.leaves || b == Blocks.leaves2;
    }

    /** Свисающая лиана длиной до len вниз */
    private static void hang(DecorationRegion r, int x, int y, int z, int meta, int len) {
        for (int n = 0; n < len && r.isAir(x, y - n, z); n++) {
            r.setBlock(x, y - n, z, Blocks.vine, meta);
        }
    }

    // ---- растения и особые фичи ----

    private static void plants(DecorationRegion r, Random rand, int x0, int y0, int z0) {
        for (int n = 0; n < 8; n++) {
            int x = x0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            int roll = rand.nextInt(100);
            int g = ground(r, x, y0, y0 + 15, z);
            if (g == NONE) {
                continue;
            }
            Block soil = r.getBlock(x, g, z);
            byte zone = zone(r, x, g, z);
            int y = g + 1;
            if (soil == Blocks.snow) {
                // Ледяные шипы на снегу
                if (zone == RootsZones.ICE_SPIKES && roll < 8) {
                    iceSpike(r, rand, x, g, z, y0 + 23);
                }
                continue;
            }
            if (soil == Blocks.mycelium) {
                if (roll < 12) {
                    r.setBlock(x, y, z, rand.nextInt(2) == 0 ? Blocks.red_mushroom : Blocks.brown_mushroom, 0);
                }
                continue;
            }
            if (soil != Blocks.grass && soil != Blocks.dirt) {
                continue;
            }
            switch (zone) {
                case RootsZones.PLAINS:
                    if (roll < 50) grass(r, x, y, z, 1);
                    else if (roll < 60) flower(r, rand, x, y, z, zone);
                    else if (roll < 64) tall(r, x, y, z, 2);
                    else if (roll < 65) patch(r, rand, x, g, z, Blocks.pumpkin);
                    break;
                case RootsZones.SUNFLOWER:
                    if (roll < 40) grass(r, x, y, z, 1);
                    else if (roll < 58) tall(r, x, y, z, 0);
                    else if (roll < 66) flower(r, rand, x, y, z, zone);
                    break;
                case RootsZones.FOREST:
                    if (roll < 35) grass(r, x, y, z, 1);
                    else if (roll < 40) grass(r, x, y, z, 2);
                    else if (roll < 48) flower(r, rand, x, y, z, zone);
                    else if (roll < 51) tall(r, x, y, z, DOUBLE_FLOWERS[rand.nextInt(3)]);
                    else if (roll < 52) patch(r, rand, x, g, z, Blocks.pumpkin);
                    break;
                case RootsZones.FLOWER_FOREST:
                    if (roll < 15) grass(r, x, y, z, 1);
                    else if (roll < 65) flower(r, rand, x, y, z, zone);
                    else if (roll < 80) tall(r, x, y, z, DOUBLE_FLOWERS[rand.nextInt(3)]);
                    break;
                case RootsZones.BIRCH:
                case RootsZones.TALL_BIRCH:
                    if (roll < 35) grass(r, x, y, z, 1);
                    else if (roll < 41) flower(r, rand, x, y, z, zone);
                    else if (roll < 43) tall(r, x, y, z, DOUBLE_FLOWERS[rand.nextInt(3)]);
                    break;
                case RootsZones.ROOFED:
                    if (roll < 25) grass(r, x, y, z, 1);
                    else if (roll < 33) smallMushroom(r, rand, x, y, z);
                    else if (roll < 36) flower(r, rand, x, y, z, zone);
                    break;
                case RootsZones.TAIGA:
                case RootsZones.MEGA_TAIGA:
                case RootsZones.MEGA_SPRUCE:
                    if (roll < 15) grass(r, x, y, z, 1);
                    else if (roll < 45) grass(r, x, y, z, 2);
                    else if (roll < 51) tall(r, x, y, z, 3);
                    else if (roll < 55) smallMushroom(r, rand, x, y, z);
                    else if (roll < 57 && zone != RootsZones.TAIGA) boulder(r, rand, x, g, z);
                    break;
                case RootsZones.HILLS:
                case RootsZones.HILLS_PLUS:
                    if (roll < 25) grass(r, x, y, z, 1);
                    else if (roll < 28) flower(r, rand, x, y, z, zone);
                    break;
                case RootsZones.SWAMP:
                    if (roll < 30) grass(r, x, y, z, 1);
                    else if (roll < 36) r.setBlock(x, y, z, Blocks.red_flower, 1);
                    else if (roll < 42) smallMushroom(r, rand, x, y, z);
                    break;
                case RootsZones.JUNGLE:
                case RootsZones.JUNGLE_EDGE:
                    if (roll < 45) grass(r, x, y, z, 1);
                    else if (roll < 67) grass(r, x, y, z, 2);
                    else if (roll < 71) tall(r, x, y, z, 3);
                    else if (roll < 73) patch(r, rand, x, g, z, Blocks.melon_block);
                    break;
                case RootsZones.SAVANNA:
                case RootsZones.SAVANNA_PLATEAU:
                    if (roll < 45) grass(r, x, y, z, 1);
                    else if (roll < 60) tall(r, x, y, z, 2);
                    else if (roll < 62) flower(r, rand, x, y, z, zone);
                    break;
                default:
                    break;
            }
        }
        // Тростник у воды вне озёр
        for (int n = 0; n < 2; n++) {
            int x = x0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            int g = ground(r, x, y0, y0 + 15, z);
            if (g != NONE) {
                reeds(r, rand, x, g, z);
            }
        }
    }

    // Двойные цветы: сирень, розовый куст, пион
    private static final int[] DOUBLE_FLOWERS = { 1, 4, 5 };
    // Цветы равнин: мак, тюльпаны, хаустония, нивяник
    private static final int[] PLAINS_FLOWERS = { 0, 3, 4, 5, 6, 7, 8 };

    private static void grass(DecorationRegion r, int x, int y, int z, int meta) {
        r.setBlock(x, y, z, Blocks.tallgrass, meta);
    }

    private static void flower(DecorationRegion r, Random rand, int x, int y, int z, byte zone) {
        int roll = rand.nextInt(10);
        if (zone == RootsZones.FLOWER_FOREST) {
            // Цветочный лес: все цветы кроме орхидеи
            int meta = rand.nextInt(8);
            r.setBlock(x, y, z, Blocks.red_flower, meta == 1 ? 8 : meta);
        } else if (roll < 4) {
            r.setBlock(x, y, z, Blocks.yellow_flower, 0);
        } else if (zone == RootsZones.PLAINS || zone == RootsZones.SUNFLOWER) {
            r.setBlock(x, y, z, Blocks.red_flower, PLAINS_FLOWERS[rand.nextInt(PLAINS_FLOWERS.length)]);
        } else {
            r.setBlock(x, y, z, Blocks.red_flower, 0);
        }
    }

    /** Двойное растение: низ meta, верх 8 */
    private static void tall(DecorationRegion r, int x, int y, int z, int meta) {
        if (r.isAir(x, y + 1, z)) {
            r.setBlock(x, y, z, Blocks.double_plant, meta);
            r.setBlock(x, y + 1, z, Blocks.double_plant, 8);
        }
    }

    private static void smallMushroom(DecorationRegion r, Random rand, int x, int y, int z) {
        r.setBlock(x, y, z, rand.nextInt(3) == 0 ? Blocks.red_mushroom : Blocks.brown_mushroom, 0);
    }

    /** Кучка тыкв или арбузов вокруг (x, g, z) на траве */
    private static void patch(DecorationRegion r, Random rand, int x, int g, int z, Block block) {
        for (int n = 0; n < 8; n++) {
            int px = x + rand.nextInt(7) - 3, pz = z + rand.nextInt(7) - 3;
            int pg = ground(r, px, g - 3, g + 3, pz);
            if (pg != NONE && r.getBlock(px, pg, pz) == Blocks.grass) {
                r.setBlock(px, pg + 1, pz, block, block == Blocks.pumpkin ? rand.nextInt(4) : 0);
            }
        }
    }

    /** Валун из замшелого булыжника (большая тайга) */
    private static void boulder(DecorationRegion r, Random rand, int x, int g, int z) {
        for (int dy = 0; dy <= 2; dy++) {
            int rad = dy == 2 ? 0 : 1;
            for (int dx = -rad; dx <= rad; dx++) {
                for (int dz = -rad; dz <= rad; dz++) {
                    if ((dy == 0 || Math.abs(dx) + Math.abs(dz) < 2 || rand.nextInt(2) == 0)
                        && r.isAir(x + dx, g + 1 + dy, z + dz)) {
                        r.setBlock(x + dx, g + 1 + dy, z + dz, Blocks.mossy_cobblestone, 0);
                    }
                }
            }
        }
    }

    /** Ледяной шип из плотного льда, как WorldGenIceSpike, в пределах окна */
    private static void iceSpike(DecorationRegion r, Random rand, int x, int g, int z, int yMax) {
        int height = Math.min(rand.nextInt(4) + 7, yMax - g);
        int width = height / 4 + rand.nextInt(2);
        for (int j = 0; j < height; j++) {
            float f = (1.0F - (float) j / height) * width;
            int k = MathHelper.ceiling_float_int(f);
            for (int dx = -k; dx <= k; dx++) {
                float fx = Math.abs(dx) - 0.25F;
                for (int dz = -k; dz <= k; dz++) {
                    float fz = Math.abs(dz) - 0.25F;
                    boolean inside = dx == 0 && dz == 0 || fx * fx + fz * fz <= f * f;
                    boolean rim = dx == -k || dx == k || dz == -k || dz == k;
                    if (inside && (!rim || rand.nextFloat() <= 0.75F)) {
                        Block b = r.getBlock(x + dx, g + 1 + j, z + dz);
                        if (b == Blocks.air || b == Blocks.snow || b == Blocks.snow_layer) {
                            r.setBlock(x + dx, g + 1 + j, z + dz, Blocks.packed_ice, 0);
                        }
                    }
                }
            }
        }
    }

    // ---- тёмные места, стены, ниши ----

    /** Грибы на полу под навесом не выше 6 блоков */
    private static void mushrooms(DecorationRegion r, Random rand, int x0, int y0, int z0) {
        for (int n = 0; n < 3; n++) {
            int x = x0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            boolean red = rand.nextInt(3) == 0;
            for (int y = y0 + 15; y >= y0; y--) {
                if (!r.isAir(x, y, z)) {
                    continue;
                }
                Block floor = r.getBlock(x, y - 1, z);
                if (floor == Blocks.air) {
                    continue;
                }
                if (floor == Blocks.stone || floor == Blocks.dirt || floor == Blocks.grass || floor == Blocks.gravel) {
                    for (int dy = 1; dy <= 6; dy++) {
                        if (!r.isAir(x, y + dy, z)) {
                            r.setBlock(x, y, z, red ? Blocks.red_mushroom : Blocks.brown_mushroom, 0);
                            break;
                        }
                    }
                }
                break;
            }
        }
    }

    /** Лианы на стенах корней во влажных зонах */
    private static void vines(DecorationRegion r, Random rand, int x0, int y0, int z0) {
        for (int n = 0; n < 10; n++) {
            int x = x0 + rand.nextInt(16), y = y0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            int len = 2 + rand.nextInt(6);
            if (!r.isAir(x, y, z)) {
                continue;
            }
            int meta = wall(r.getBlock(x + 1, y, z)) ? VINE_PX
                : wall(r.getBlock(x - 1, y, z)) ? VINE_NX
                    : wall(r.getBlock(x, y, z + 1)) ? VINE_PZ : wall(r.getBlock(x, y, z - 1)) ? VINE_NZ : 0;
            if (meta != 0) {
                hang(r, x, y, z, meta, len);
            }
        }
    }

    private static boolean wall(Block b) {
        return b == Blocks.stone || b == Blocks.dirt || b == Blocks.grass || b == Blocks.mossy_cobblestone;
    }

    /** Светокамень в нишах нижних сторон: редкие источники света */
    private static void glowstone(DecorationRegion r, Random rand, int x0, int y0, int z0) {
        for (int n = 0; n < 2; n++) {
            int x = x0 + rand.nextInt(16), z = z0 + rand.nextInt(16);
            boolean place = rand.nextInt(3) == 0;
            for (int y = y0; y < y0 + 16; y++) {
                if (r.isAir(x, y, z) && r.getBlock(x, y + 1, z) == Blocks.stone) {
                    if (place) {
                        r.setBlock(x, y + 1, z, Blocks.glowstone, 0);
                    }
                    break;
                }
            }
        }
    }

    // ---- общее ----

    private static boolean isSoil(Block b) {
        return b == Blocks.grass || b == Blocks.dirt
            || b == Blocks.sand
            || b == Blocks.snow
            || b == Blocks.mycelium
            || b == Blocks.gravel;
    }

    /** Верхняя почва с воздухом над ней в yLow..yHigh столбика или NONE */
    private static int ground(DecorationRegion r, int x, int yLow, int yHigh, int z) {
        boolean airAbove = r.isAir(x, yHigh + 1, z);
        for (int y = yHigh; y >= yLow; y--) {
            Block b = r.getBlock(x, y, z);
            if (airAbove && isSoil(b)) {
                return y;
            }
            airAbove = b == Blocks.air;
        }
        return NONE;
    }
}

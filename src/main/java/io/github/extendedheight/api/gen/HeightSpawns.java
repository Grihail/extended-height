package io.github.extendedheight.api.gen;

import java.util.function.Predicate;

import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.world.WorldServer;
import net.minecraft.world.biome.BiomeGenBase;

import io.github.extendedheight.core.HeightSpawnIndex;

/**
 * Правила естественного спавна мобов по высоте. <b>Экспериментальное API</b> (кубический мир): действует только в
 * кубических мирах, в ванильных и фиксированных мирах спавн не меняется.
 * <p>
 * Правило — запись спавна (класс, вес) в диапазоне y {@code [minY, maxY]}, по желанию с фильтром биома (биом в точке,
 * {@code ExtendedHeight.getBiome}) и измерения. В точке спавна список кандидатов строится так:
 * <ul>
 * <li>подходящие правила добавляют свои записи к списку биома ({@code getPossibleCreatures} и
 * {@code WorldEvent.PotentialSpawns});</li>
 * <li>если хоть одно подходящее правило помечено {@link Rule#replace()}, список биома не берётся — только правила;</li>
 * <li>класс с правилом {@link Rule#only()} убирается из списка биома везде, где не действует ни одно его
 * {@code only}-правило (биом при этом не проверяется).</li>
 * </ul>
 * Правила ищутся по высоте двоичным поиском, без перебора всех правил. Регистрировать — в init, до загрузки миров;
 * правило после {@link Rule#register()} не меняется.
 */
public final class HeightSpawns {

    private HeightSpawns() {}

    /** Новое правило; тип — monster, creature, waterCreature или ambient */
    public static Rule rule(Class<? extends EntityLiving> entity, EnumCreatureType type) {
        if (entity == null || type == null) {
            throw new IllegalArgumentException("entity and type are required");
        }
        return new Rule(entity, type);
    }

    /** Снять зарегистрированное правило */
    public static void unregister(Rule rule) {
        HeightSpawnIndex.remove(rule);
    }

    /**
     * Запись, которую выберет кубический спавн в точке (тем же {@code world.rand}); null — никого. Главный поток.
     * Без подходящих правил — то же, что {@code world.spawnRandomCreature}.
     */
    public static BiomeGenBase.SpawnListEntry pick(WorldServer world, EnumCreatureType type, int x, int y, int z) {
        return HeightSpawnIndex.pick(world, type, x, y, z);
    }

    /** Правило спавна; методы-настройки возвращают его же */
    public static final class Rule {

        private final Class<? extends EntityLiving> entity;
        private final EnumCreatureType type;
        private int weight = 10, minGroup = 1, maxGroup = 4;
        private int minY = Integer.MIN_VALUE, maxY = Integer.MAX_VALUE;
        private Predicate<BiomeGenBase> biomes;
        private Integer dimension;
        private boolean replace, only;
        private volatile BiomeGenBase.SpawnListEntry entry;

        private Rule(Class<? extends EntityLiving> entity, EnumCreatureType type) {
            this.entity = entity;
            this.type = type;
        }

        private void mutable() {
            if (entry != null) {
                throw new IllegalStateException("rule is already registered");
            }
        }

        /** Вес среди кандидатов, как в списках биома (у ванильных монстров 100, у ведьмы 5); по умолчанию 10 */
        public Rule weight(int weight) {
            mutable();
            if (weight <= 0) {
                throw new IllegalArgumentException("weight must be > 0");
            }
            this.weight = weight;
            return this;
        }

        /**
         * Размер группы записи спавна. Естественный спавн 1.7.10 (и кубический) его не использует — стаю ограничивает
         * {@code getMaxSpawnPackSize} моба; хранится для совместимости с {@code SpawnListEntry}
         */
        public Rule group(int min, int max) {
            mutable();
            if (min < 1 || max < min) {
                throw new IllegalArgumentException("group must be 1 <= min <= max");
            }
            this.minGroup = min;
            this.maxGroup = max;
            return this;
        }

        /** Диапазон y точки спавна, оба конца включительно */
        public Rule between(int minY, int maxY) {
            mutable();
            if (maxY < minY) {
                throw new IllegalArgumentException("maxY < minY");
            }
            this.minY = minY;
            this.maxY = maxY;
            return this;
        }

        /** Фильтр биома в точке; null — любой. Зовётся при спавне, должен быть дешёвым */
        public Rule biomes(Predicate<BiomeGenBase> biomes) {
            mutable();
            this.biomes = biomes;
            return this;
        }

        /** Только это измерение; по умолчанию — все кубические */
        public Rule dimension(int dimensionId) {
            mutable();
            this.dimension = dimensionId;
            return this;
        }

        /** Там, где правило подходит, список биома не берётся: кандидаты — только подходящие правила */
        public Rule replace() {
            mutable();
            this.replace = true;
            return this;
        }

        /** Этот класс в этом типе спавнится только в диапазонах своих only-правил: из списка биома вне них убирается */
        public Rule only() {
            mutable();
            this.only = true;
            return this;
        }

        /** Включить правило */
        public Rule register() {
            synchronized (this) {
                mutable();
                entry = new BiomeGenBase.SpawnListEntry(entity, weight, minGroup, maxGroup);
            }
            HeightSpawnIndex.add(this);
            return this;
        }

        public Class<? extends EntityLiving> entity() {
            return entity;
        }

        public EnumCreatureType type() {
            return type;
        }

        public int weight() {
            return weight;
        }

        public int minY() {
            return minY;
        }

        public int maxY() {
            return maxY;
        }

        public boolean isReplace() {
            return replace;
        }

        public boolean isOnly() {
            return only;
        }

        /** Подходит ли измерение */
        public boolean inDimension(int dimensionId) {
            return dimension == null || dimension == dimensionId;
        }

        /** Подходит ли биом; null-фильтр — любой */
        public boolean inBiome(BiomeGenBase biome) {
            return biomes == null || biome != null && biomes.test(biome);
        }

        /** Есть ли фильтр биома */
        public boolean hasBiomeFilter() {
            return biomes != null;
        }

        /** Запись спавна; null до register() */
        public BiomeGenBase.SpawnListEntry entry() {
            return entry;
        }
    }
}

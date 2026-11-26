package io.github.extendedheight.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import net.minecraft.entity.EnumCreatureType;
import net.minecraft.util.WeightedRandom;
import net.minecraft.world.WorldServer;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.event.ForgeEventFactory;

import io.github.extendedheight.api.gen.HeightSpawns;

/** Индекс правил спавна по высоте: отрезки y и правила, которые их покрывают; поиск двоичный */
public final class HeightSpawnIndex {

    private static final HeightSpawns.Rule[] NONE = new HeightSpawns.Rule[0];

    /** Все правила; меняется под замком, снимок — volatile */
    private static final List<HeightSpawns.Rule> RULES = new ArrayList<>();
    private static volatile Map<EnumCreatureType, TypeIndex> snapshot = new IdentityHashMap<>();

    private HeightSpawnIndex() {}

    /** Правила одного типа существ */
    private static final class TypeIndex {

        /** Начала отрезков по возрастанию; отрезок 0 — ниже bounds[0] */
        final int[] bounds;
        /** Правила, покрывающие отрезок k */
        final HeightSpawns.Rule[][] cover;
        /** Классы с only-правилами и их only-правила */
        final Class<?>[] onlyClasses;
        final HeightSpawns.Rule[][] onlyRules;

        TypeIndex(List<HeightSpawns.Rule> rules) {
            TreeSet<Integer> starts = new TreeSet<>();
            List<Class<?>> only = new ArrayList<>();
            for (HeightSpawns.Rule r : rules) {
                starts.add(r.minY());
                if (r.maxY() != Integer.MAX_VALUE) {
                    starts.add(r.maxY() + 1);
                }
                if (r.isOnly() && !only.contains(r.entity())) {
                    only.add(r.entity());
                }
            }
            bounds = new int[starts.size()];
            int i = 0;
            for (int s : starts) {
                bounds[i++] = s;
            }
            cover = new HeightSpawns.Rule[bounds.length + 1][];
            for (int k = 0; k <= bounds.length; k++) {
                // Представитель отрезка: его нижний y (у отрезка 0 — ниже первой границы)
                int y = k == 0
                    ? (bounds.length == 0 || bounds[0] == Integer.MIN_VALUE ? Integer.MIN_VALUE : bounds[0] - 1)
                    : bounds[k - 1];
                List<HeightSpawns.Rule> c = new ArrayList<>();
                for (HeightSpawns.Rule r : rules) {
                    if (r.minY() <= y && y <= r.maxY()) {
                        c.add(r);
                    }
                }
                cover[k] = c.isEmpty() ? NONE : c.toArray(NONE);
            }
            onlyClasses = only.toArray(new Class<?>[0]);
            onlyRules = new HeightSpawns.Rule[onlyClasses.length][];
            for (int k = 0; k < onlyClasses.length; k++) {
                List<HeightSpawns.Rule> c = new ArrayList<>();
                for (HeightSpawns.Rule r : rules) {
                    if (r.isOnly() && r.entity() == onlyClasses[k]) {
                        c.add(r);
                    }
                }
                onlyRules[k] = c.toArray(NONE);
            }
        }

        HeightSpawns.Rule[] at(int y) {
            int i = Arrays.binarySearch(bounds, y);
            return cover[i >= 0 ? i + 1 : -i - 1];
        }
    }

    public static void add(HeightSpawns.Rule rule) {
        synchronized (RULES) {
            RULES.add(rule);
            rebuild();
        }
    }

    public static void remove(HeightSpawns.Rule rule) {
        synchronized (RULES) {
            if (RULES.remove(rule)) {
                rebuild();
            }
        }
    }

    private static void rebuild() {
        Map<EnumCreatureType, List<HeightSpawns.Rule>> byType = new IdentityHashMap<>();
        for (HeightSpawns.Rule r : RULES) {
            byType.computeIfAbsent(r.type(), t -> new ArrayList<>())
                .add(r);
        }
        Map<EnumCreatureType, TypeIndex> next = new IdentityHashMap<>();
        for (Map.Entry<EnumCreatureType, List<HeightSpawns.Rule>> e : byType.entrySet()) {
            next.put(e.getKey(), new TypeIndex(e.getValue()));
        }
        snapshot = next;
    }

    /** Есть ли правила для типа */
    public static boolean hasRules(EnumCreatureType type) {
        return snapshot.get(type) != null;
    }

    /** Выбор записи спавна с учётом правил; без подходящих — ванильный spawnRandomCreature */
    @SuppressWarnings("unchecked")
    public static BiomeGenBase.SpawnListEntry pick(WorldServer world, EnumCreatureType type, int x, int y, int z) {
        TypeIndex ti = snapshot.get(type);
        if (ti == null) {
            return world.spawnRandomCreature(type, x, y, z);
        }
        HeightSpawns.Rule[] cover = ti.at(y);
        int dim = world.provider.dimensionId;
        BiomeGenBase biome = null;
        List<BiomeGenBase.SpawnListEntry> extra = null;
        boolean replace = false;
        for (HeightSpawns.Rule r : cover) {
            if (!r.inDimension(dim)) {
                continue;
            }
            if (r.hasBiomeFilter()) {
                if (biome == null) {
                    biome = BiomeLookup.at(world, x, y, z);
                }
                if (!r.inBiome(biome)) {
                    continue;
                }
            }
            if (extra == null) {
                extra = new ArrayList<>(cover.length);
            }
            extra.add(r.entry());
            replace |= r.isReplace();
        }
        // Классы, которым здесь нельзя: only-правило есть, но ни одно не покрывает y
        List<Class<?>> banned = null;
        for (int k = 0; k < ti.onlyClasses.length; k++) {
            Class<?> c = ti.onlyClasses[k];
            boolean allowed = false;
            boolean anyHere = false;
            for (HeightSpawns.Rule r : cover) {
                if (r.isOnly() && r.entity() == c && r.inDimension(dim)) {
                    allowed = true;
                    break;
                }
            }
            if (!allowed) {
                for (HeightSpawns.Rule r : ti.onlyRules[k]) {
                    anyHere |= r.inDimension(dim);
                }
                if (anyHere) {
                    if (banned == null) {
                        banned = new ArrayList<>(2);
                    }
                    banned.add(c);
                }
            }
        }
        if (extra == null && banned == null) {
            return world.spawnRandomCreature(type, x, y, z);
        }
        List<BiomeGenBase.SpawnListEntry> list = new ArrayList<>();
        if (!replace) {
            List<BiomeGenBase.SpawnListEntry> base = world.getChunkProvider()
                .getPossibleCreatures(type, x, y, z);
            base = ForgeEventFactory.getPotentialSpawns(world, type, x, y, z, base);
            if (base != null) {
                for (BiomeGenBase.SpawnListEntry e : base) {
                    if (banned == null || !banned.contains(e.entityClass)) {
                        list.add(e);
                    }
                }
            }
        }
        if (extra != null) {
            list.addAll(extra);
        }
        return list.isEmpty() ? null : (BiomeGenBase.SpawnListEntry) WeightedRandom.getRandomItem(world.rand, list);
    }
}

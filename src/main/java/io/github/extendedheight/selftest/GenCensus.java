package io.github.extendedheight.selftest;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.BiomeManager;
import net.minecraftforge.common.MinecraftForge;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.util.Textifier;
import org.objectweb.asm.util.TraceMethodVisitor;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import cpw.mods.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper;
import cpw.mods.fml.common.eventhandler.Event;
import cpw.mods.fml.common.eventhandler.EventBus;
import cpw.mods.fml.common.eventhandler.IEventListener;
import cpw.mods.fml.common.eventhandler.ListenerList;

/** Фаза census: кто вмешивается в ванильную генерацию — события, миксины, ASM */
final class GenCensus {

    /** Классы «своего кода» G7: их правки чужими модами свой генератор не увидит */
    static final String[] OWN_CODE = { "net.minecraft.world.gen.ChunkProviderGenerate",
        "net.minecraft.world.gen.NoiseGenerator", "net.minecraft.world.gen.NoiseGeneratorOctaves",
        "net.minecraft.world.gen.NoiseGeneratorPerlin", "net.minecraft.world.gen.NoiseGeneratorImproved",
        "net.minecraft.world.gen.NoiseGeneratorSimplex", "net.minecraft.world.gen.MapGenBase",
        "net.minecraft.world.gen.MapGenCaves", "net.minecraft.world.gen.MapGenRavine",
        "net.minecraft.world.gen.layer.GenLayer", "net.minecraft.world.gen.layer.GenLayerAddIsland",
        "net.minecraft.world.gen.layer.GenLayerAddMushroomIsland", "net.minecraft.world.gen.layer.GenLayerAddSnow",
        "net.minecraft.world.gen.layer.GenLayerBiome", "net.minecraft.world.gen.layer.GenLayerBiomeEdge",
        "net.minecraft.world.gen.layer.GenLayerDeepOcean", "net.minecraft.world.gen.layer.GenLayerEdge",
        "net.minecraft.world.gen.layer.GenLayerFuzzyZoom", "net.minecraft.world.gen.layer.GenLayerHills",
        "net.minecraft.world.gen.layer.GenLayerIsland", "net.minecraft.world.gen.layer.GenLayerRareBiome",
        "net.minecraft.world.gen.layer.GenLayerRemoveTooMuchOcean", "net.minecraft.world.gen.layer.GenLayerRiver",
        "net.minecraft.world.gen.layer.GenLayerRiverInit", "net.minecraft.world.gen.layer.GenLayerRiverMix",
        "net.minecraft.world.gen.layer.GenLayerShore", "net.minecraft.world.gen.layer.GenLayerSmooth",
        "net.minecraft.world.gen.layer.GenLayerVoronoiZoom", "net.minecraft.world.gen.layer.GenLayerZoom",
        "net.minecraft.world.gen.layer.IntCache", "net.minecraft.world.biome.WorldChunkManager",
        "net.minecraft.world.biome.BiomeCache", "net.minecraft.world.biome.BiomeGenBase",
        "net.minecraft.world.biome.BiomeGenMesa", "net.minecraft.world.biome.BiomeGenHills",
        "net.minecraft.world.biome.BiomeGenSavanna", "net.minecraft.world.biome.BiomeGenSwamp",
        "net.minecraft.world.biome.BiomeGenTaiga", "net.minecraft.world.biome.BiomeGenMutated",
        "net.minecraft.world.biome.BiomeGenSnow", "net.minecraft.world.biome.BiomeGenOcean",
        "net.minecraft.world.biome.BiomeGenRiver", "net.minecraft.world.biome.BiomeGenBeach",
        "net.minecraft.world.biome.BiomeGenDesert", "net.minecraft.world.biome.BiomeGenStoneBeach",
        "net.minecraft.world.biome.BiomeGenPlains", "net.minecraft.world.biome.BiomeGenForest",
        "net.minecraft.world.biome.BiomeGenJungle", "net.minecraft.world.biome.BiomeGenMushroomIsland" };

    /** Общие с игрой, но на них смотрим: что меняет populate и украшение */
    static final String[] SHARED = { "net.minecraft.world.biome.BiomeDecorator",
        "net.minecraft.world.gen.feature.WorldGenMinable", "net.minecraft.world.gen.feature.WorldGenLakes",
        "net.minecraft.world.gen.feature.WorldGenDungeons", "net.minecraft.world.SpawnerAnimals",
        "net.minecraft.world.gen.structure.MapGenStructure", "net.minecraft.world.gen.ChunkProviderServer",
        "net.minecraft.world.chunk.Chunk", "net.minecraft.world.World" };

    /** Трансформеры FML и Forge — часть эталона «ваниль + Forge» */
    private static final String[] REFERENCE_TRANSFORMERS = { "cpw.mods.fml.", "net.minecraftforge." };

    static final String[] EVENTS = { "net.minecraftforge.event.terraingen.ChunkProviderEvent$ReplaceBiomeBlocks",
        "net.minecraftforge.event.terraingen.ChunkProviderEvent$InitNoiseField",
        "net.minecraftforge.event.terraingen.InitMapGenEvent", "net.minecraftforge.event.terraingen.InitNoiseGensEvent",
        "net.minecraftforge.event.terraingen.WorldTypeEvent$InitBiomeGens",
        "net.minecraftforge.event.terraingen.WorldTypeEvent$BiomeSize",
        "net.minecraftforge.event.terraingen.BiomeEvent$CreateDecorator",
        "net.minecraftforge.event.terraingen.PopulateChunkEvent$Pre",
        "net.minecraftforge.event.terraingen.PopulateChunkEvent$Post",
        "net.minecraftforge.event.terraingen.PopulateChunkEvent$Populate",
        "net.minecraftforge.event.terraingen.DecorateBiomeEvent$Pre",
        "net.minecraftforge.event.terraingen.DecorateBiomeEvent$Post",
        "net.minecraftforge.event.terraingen.DecorateBiomeEvent$Decorate",
        "net.minecraftforge.event.terraingen.OreGenEvent$Pre", "net.minecraftforge.event.terraingen.OreGenEvent$Post",
        "net.minecraftforge.event.terraingen.OreGenEvent$GenerateMinable",
        "net.minecraftforge.event.world.ChunkEvent$Load" };

    private final SelfTest test;

    GenCensus(SelfTest test) {
        this.test = test;
    }

    void run() {
        events();
        biomes();
        classes("own", OWN_CODE);
        classes("shared", SHARED);
    }

    // ---- события ----

    private void events() {
        Map<String, EventBus> buses = new LinkedHashMap<>();
        buses.put("EVENT_BUS", MinecraftForge.EVENT_BUS);
        buses.put("TERRAIN_GEN_BUS", MinecraftForge.TERRAIN_GEN_BUS);
        buses.put("ORE_GEN_BUS", MinecraftForge.ORE_GEN_BUS);
        for (String name : EVENTS) {
            try {
                Class<?> type = Class.forName(name);
                // Статическое поле ListenerList добавляет EventSubscriptionTransformer; имя ищем по типу
                ListenerList listeners = null;
                for (Field f : type.getDeclaredFields()) {
                    if (f.getType() == ListenerList.class && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        listeners = (ListenerList) f.get(null);
                    }
                }
                if (listeners == null) {
                    // Список создаётся в конструкторе первого экземпляра события
                    test.info("census event " + simple(name) + ": no listener list yet (event never constructed)");
                    continue;
                }
                for (Map.Entry<String, EventBus> bus : buses.entrySet()) {
                    Field id = EventBus.class.getDeclaredField("busID");
                    id.setAccessible(true);
                    IEventListener[] found = listeners.getListeners((Integer) id.get(bus.getValue()));
                    for (IEventListener l : found) {
                        String s = String.valueOf(l);
                        // Маркеры приоритета EventPriority — не подписчики
                        if (!(l instanceof cpw.mods.fml.common.eventhandler.EventPriority)) {
                            test.info("census event " + simple(name) + " @" + bus.getKey() + ": " + s);
                        }
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                test.info("census event " + simple(name) + ": " + e);
            }
        }
        // Событие базового класса Event — не ловится (ловят все)
        test.info("census events done (" + Event.class.getName() + " subclasses above)");
    }

    private static String simple(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    // ---- биомы ----

    private void biomes() {
        for (BiomeGenBase b : BiomeGenBase.getBiomeGenArray()) {
            if (b != null && !b.getClass()
                .getName()
                .startsWith("net.minecraft.")) {
                test.info(
                    "census modded biome " + b.biomeID
                        + " "
                        + b.biomeName
                        + ": "
                        + b.getClass()
                            .getName());
            }
        }
        for (BiomeManager.BiomeType type : BiomeManager.BiomeType.values()) {
            List<String> names = new ArrayList<>();
            for (BiomeManager.BiomeEntry e : BiomeManager.getBiomes(type)) {
                names.add(e.biome.biomeName + ":" + e.itemWeight);
            }
            test.info(
                "census BiomeManager " + type
                    + (BiomeManager.isTypeListModded(type) ? " (MODDED)" : " (vanilla)")
                    + ": "
                    + names);
        }
    }

    // ---- миксины и ASM ----

    private void classes(String group, String[] names) {
        for (String name : names) {
            mixins(group, name);
            transformers(group, name);
        }
    }

    private void mixins(String group, String name) {
        try {
            // Имя класса Mixin хранит то с точками, то со слешами: берём оба
            Set<IMixinInfo> infos = new java.util.HashSet<>(Mixins.getMixinsForClass(name));
            infos.addAll(Mixins.getMixinsForClass(name.replace('.', '/')));
            TreeSet<String> list = new TreeSet<>();
            for (IMixinInfo i : infos) {
                list.add(
                    i.getClassName() + " ["
                        + i.getConfig()
                            .getName()
                        + "]");
            }
            for (String m : list) {
                test.info("census " + group + " " + simple(name) + " mixin: " + m);
            }
        } catch (RuntimeException e) {
            test.info("census " + group + " " + simple(name) + " mixins: " + e);
        }
    }

    /** Прогоняет цепочку трансформеров над исходными байтами и пишет, кто изменил какие методы */
    private void transformers(String group, String name) {
        try {
            String internal = name.replace('.', '/');
            String untransformed = FMLDeobfuscatingRemapper.INSTANCE.unmap(internal)
                .replace('/', '.');
            byte[] bytes = Launch.classLoader.getClassBytes(untransformed);
            if (bytes == null) {
                test.info("census " + group + " " + simple(name) + ": no class bytes for " + untransformed);
                return;
            }
            Map<String, String> before = null;
            for (IClassTransformer t : Launch.classLoader.getTransformers()) {
                String tName = t.getClass()
                    .getName();
                // Миксины учтены выше; повторный прогон их трансформера небезопасен
                if (tName.contains("mixin") || tName.contains("Mixin")) {
                    continue;
                }
                byte[] next;
                try {
                    next = t.transform(untransformed, name, bytes);
                } catch (Throwable e) {
                    test.info("census " + group + " " + simple(name) + " transformer " + tName + " threw " + e);
                    continue;
                }
                if (next == null || Arrays.equals(next, bytes)) {
                    continue;
                }
                Map<String, String> after = methods(next);
                if (before == null) {
                    before = methods(bytes);
                }
                boolean reference = false;
                for (String p : REFERENCE_TRANSFORMERS) {
                    reference |= tName.startsWith(p);
                }
                TreeSet<String> changed = diff(before, after);
                if (!changed.isEmpty() && !reference) {
                    test.info("census " + group + " " + simple(name) + " ASM " + tName + ": " + changed);
                }
                bytes = next;
                before = after;
            }
        } catch (Throwable e) {
            test.info("census " + group + " " + simple(name) + " transformers: " + e);
        }
    }

    /** Метод -> текст инструкций без кадров и номеров строк */
    private static Map<String, String> methods(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
        Map<String, String> out = new TreeMap<>();
        for (MethodNode m : node.methods) {
            Textifier text = new Textifier();
            m.accept(new TraceMethodVisitor(text));
            StringWriter sw = new StringWriter();
            text.print(new PrintWriter(sw));
            out.put(m.name + m.desc, sw.toString());
        }
        return out;
    }

    /** Методы, изменённые, добавленные (+) или удалённые (-); имена после деобфускации сопоставляются как есть */
    private static TreeSet<String> diff(Map<String, String> a, Map<String, String> b) {
        TreeSet<String> out = new TreeSet<>();
        for (Map.Entry<String, String> e : b.entrySet()) {
            String old = a.get(e.getKey());
            if (old == null) {
                out.add("+" + e.getKey());
            } else if (!old.equals(e.getValue())) {
                out.add(e.getKey());
            }
        }
        for (String k : a.keySet()) {
            if (!b.containsKey(k)) {
                out.add("-" + k);
            }
        }
        return out;
    }
}

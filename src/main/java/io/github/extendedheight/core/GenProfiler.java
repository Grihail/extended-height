package io.github.extendedheight.core;

import java.util.concurrent.atomic.AtomicLongArray;

/** Профайлер этапов генерации: собственное время этапа без вложенных; хуки — миксины profile, только по маркеру */
public final class GenProfiler {

    /** Этапы; время вложенного этапа не входит во время внешнего */
    public enum Stage {
        /** originalLoadChunk без вложенных: генератор (заполнение, конструктор Chunk, toChunk, первичный свет) */
        LOAD_GEN,
        /** AnvilChunkLoader.loadChunk__Async без разбора NBT: поиск в регионе, чтение и распаковка */
        DISK_LOAD,
        /** readChunkFromNBT */
        NBT_READ,
        ON_LOAD,
        /** Chunk.populateChunk без вложенных: проверки соседей */
        POPULATE_CHECK,
        /** func_150809_p перед populate (ChunkProviderServer.populate) */
        LIGHT_POPULATE_PRE,
        /** IChunkProvider.populate генератора без setBlock и света */
        POPULATE_GEN,
        /** GameRegistry.generateWorld (IWorldGenerator модов) */
        POPULATE_IWG,
        /** func_150804_b без вложенных: recheckGaps */
        LIGHT_TICK,
        /** func_150809_p из тика чанка (повторный свет) */
        LIGHT_POPULATE_TICK,
        /** World.setBlock без света и пересчёта столбца */
        SET_BLOCK,
        /** Chunk.relightBlock из func_150807_a */
        RELIGHT_COLUMN,
        /** World.updateLightByType */
        LIGHT_BFS,
        /** AnvilChunkLoader.saveChunk: NBT чанка в главном потоке */
        SAVE_NBT,
        /** writeChunkNBTTags: сжатие и запись в потоке ввода-вывода */
        SAVE_IO,
        /** WorldServer.func_147456_g без вложенных: обход активных чанков (погода, проверки) */
        CHUNK_TICKS,
        /** Block.updateTick из случайных тиков */
        RANDOM_TICK
    }

    private static final Stage[] STAGES = Stage.values();
    private static final AtomicLongArray NANOS = new AtomicLongArray(STAGES.length);
    private static final AtomicLongArray COUNTS = new AtomicLongArray(STAGES.length);
    /** Время этапа с вложенными по родителю: [этап * (N + 1) + родитель], родитель N — нет родителя */
    private static final AtomicLongArray INCLUSIVE = new AtomicLongArray(STAGES.length * (STAGES.length + 1));

    /** Стек этапов потока; время с последней отметки идёт верхнему этапу */
    private static final class Frame {

        final int[] stack = new int[64];
        final long[] start = new long[64];
        int depth;
        long mark;
    }

    private static final ThreadLocal<Frame> FRAMES = ThreadLocal.withInitial(Frame::new);

    private GenProfiler() {}

    public static boolean enabled() {
        return MixinPlugin.profileWorldgen();
    }

    public static void enter(Stage stage) {
        Frame f = FRAMES.get();
        long now = System.nanoTime();
        if (f.depth > 0 && f.depth <= f.stack.length) {
            NANOS.addAndGet(f.stack[f.depth - 1], now - f.mark);
        }
        if (f.depth < f.stack.length) {
            f.stack[f.depth] = stage.ordinal();
            f.start[f.depth] = now;
        }
        f.depth++;
        f.mark = now;
        COUNTS.incrementAndGet(stage.ordinal());
    }

    /** Выход из этапа; этапы над ним (выход пропущен исключением) снимаются, выход без входа игнорируется */
    public static void exit(Stage stage) {
        Frame f = FRAMES.get();
        long now = System.nanoTime();
        if (f.depth > f.stack.length) {
            // Переполнение стека: этапы глубже 64 не учитываются
            f.depth--;
            f.mark = now;
            return;
        }
        int i = f.depth - 1;
        while (i >= 0 && f.stack[i] != stage.ordinal()) {
            i--;
        }
        if (i < 0) {
            return;
        }
        NANOS.addAndGet(f.stack[f.depth - 1], now - f.mark);
        int parent = i > 0 ? f.stack[i - 1] : STAGES.length;
        INCLUSIVE.addAndGet(stage.ordinal() * (STAGES.length + 1) + parent, now - f.start[i]);
        f.depth = i;
        f.mark = now;
    }

    public static void reset() {
        for (int i = 0; i < STAGES.length; i++) {
            NANOS.set(i, 0);
            COUNTS.set(i, 0);
        }
        for (int i = 0; i < INCLUSIVE.length(); i++) {
            INCLUSIVE.set(i, 0);
        }
    }

    public static long nanos(Stage stage) {
        return NANOS.get(stage.ordinal());
    }

    public static long count(Stage stage) {
        return COUNTS.get(stage.ordinal());
    }

    /** Время этапа с вложенными внутри родителя; parent null — на вершине стека */
    public static long inclusiveNanos(Stage stage, Stage parent) {
        return INCLUSIVE
            .get(stage.ordinal() * (STAGES.length + 1) + (parent == null ? STAGES.length : parent.ordinal()));
    }

    /** Снимок: [этап][0] — наносекунды, [этап][1] — вызовы */
    public static long[][] snapshot() {
        long[][] s = new long[STAGES.length][2];
        for (int i = 0; i < STAGES.length; i++) {
            s[i][0] = NANOS.get(i);
            s[i][1] = COUNTS.get(i);
        }
        return s;
    }
}

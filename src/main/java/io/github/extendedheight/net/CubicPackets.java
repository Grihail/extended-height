package io.github.extendedheight.net;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLongArray;

import net.minecraft.network.EnumConnectionState;

import com.google.common.collect.BiMap;

/** C5: пакеты кубического мира (проект, 7.1) — только в кубических мирах; счётчики для стенда */
public final class CubicPackets {

    public static final int S_WORLDS = 0x67;
    public static final int S_COLUMN = 0x68;
    public static final int S_CUBES = 0x69;
    public static final int S_CUBE_UNLOAD = 0x6A;
    public static final int S_COLUMN_UNLOAD = 0x6B;
    public static final int S_CUBE_BLOCKS = 0x6D;
    /** C7: подтверждение пакета кубов (клиент → сервер) */
    public static final int C_CUBE_ACK = 0x62;

    /** Слоты счётчиков: пакетов отправлено и принято */
    public static final int WORLDS = 0, COLUMN = 1, CUBES = 2, CUBE_UNLOAD = 3, COLUMN_UNLOAD = 4, CUBE_BLOCKS = 5,
        DROPPED_VANILLA = 6;
    public static final String[] NAMES = { "CubicWorlds", "CubicColumn", "Cubes", "CubeUnload", "ColumnUnload",
        "CubeBlocks", "DroppedVanillaChunk" };
    public static final AtomicLongArray SENT = new AtomicLongArray(NAMES.length);
    public static final AtomicLongArray RECEIVED = new AtomicLongArray(NAMES.length);

    private CubicPackets() {}

    @SuppressWarnings("rawtypes")
    static void register(BiMap serverIds, BiMap clientIds, Map<Class<?>, EnumConnectionState> byClass) {
        ExtPackets.registerOne(clientIds, byClass, C_CUBE_ACK, CPacketCubeAck.class, "CLIENT->SERVER");
        ExtPackets.registerOne(serverIds, byClass, S_WORLDS, SPacketCubicWorlds.class, "SERVER->CLIENT");
        ExtPackets.registerOne(serverIds, byClass, S_COLUMN, SPacketCubicColumn.class, "SERVER->CLIENT");
        ExtPackets.registerOne(serverIds, byClass, S_CUBES, SPacketCubes.class, "SERVER->CLIENT");
        ExtPackets.registerOne(serverIds, byClass, S_CUBE_UNLOAD, SPacketCubeUnload.class, "SERVER->CLIENT");
        ExtPackets.registerOne(serverIds, byClass, S_COLUMN_UNLOAD, SPacketColumnUnload.class, "SERVER->CLIENT");
        ExtPackets.registerOne(serverIds, byClass, S_CUBE_BLOCKS, SPacketCubeBlocks.class, "SERVER->CLIENT");
    }

    /** Строка счётчиков: отправлено/принято */
    public static String stats() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < NAMES.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(NAMES[i])
                .append(' ')
                .append(SENT.get(i))
                .append('/')
                .append(RECEIVED.get(i));
        }
        return sb.toString();
    }
}

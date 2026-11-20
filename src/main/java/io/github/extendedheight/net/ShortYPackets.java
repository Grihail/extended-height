package io.github.extendedheight.net;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLongArray;

import net.minecraft.block.Block;
import net.minecraft.network.EnumConnectionState;
import net.minecraft.network.INetHandler;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.client.C12PacketUpdateSign;
import net.minecraft.network.play.server.S0APacketUseBed;
import net.minecraft.network.play.server.S24PacketBlockAction;
import net.minecraft.network.play.server.S33PacketUpdateSign;
import net.minecraft.network.play.server.S35PacketUpdateTileEntity;
import net.minecraft.world.World;

import com.google.common.collect.BiMap;

import io.github.extendedheight.core.YBounds;

/** C7: S24, S35, S33, C12 (y — short) и S0A (y — байт) с y как int; только в кубическом мире и только вне их предела */
public final class ShortYPackets {

    public static final int S_BLOCK_ACTION = 0x65;
    public static final int S_TILE = 0x6C;
    public static final int S_SIGN = 0x6E;
    public static final int S_BED = 0x6F;
    public static final int C_SIGN = 0x63;

    /** Слоты счётчиков */
    public static final int BLOCK_ACTION = 0, TILE = 1, SIGN = 2, BED = 3, CLIENT_SIGN = 4;
    public static final String[] NAMES = { "ExtBlockAction", "ExtTileEntity", "ExtSign", "ExtUseBed", "ExtClientSign" };
    public static final AtomicLongArray SENT = new AtomicLongArray(NAMES.length);
    public static final AtomicLongArray RECEIVED = new AtomicLongArray(NAMES.length);

    private ShortYPackets() {}

    @SuppressWarnings("rawtypes")
    static void register(BiMap serverIds, BiMap clientIds, Map<Class<?>, EnumConnectionState> byClass) {
        ExtPackets.registerOne(serverIds, byClass, S_BLOCK_ACTION, BlockAction.class, "SERVER->CLIENT");
        ExtPackets.registerOne(serverIds, byClass, S_TILE, TileUpdate.class, "SERVER->CLIENT");
        ExtPackets.registerOne(serverIds, byClass, S_SIGN, SignUpdate.class, "SERVER->CLIENT");
        ExtPackets.registerOne(serverIds, byClass, S_BED, UseBed.class, "SERVER->CLIENT");
        ExtPackets.registerOne(clientIds, byClass, C_SIGN, ClientSign.class, "CLIENT->SERVER");
    }

    /** y не помещается в short */
    static boolean outsideShort(int y) {
        return y < Short.MIN_VALUE || y > Short.MAX_VALUE;
    }

    /** Замена исходящего пакета; null — не наш случай */
    static Packet swap(INetHandler handler, Packet packet) {
        Class<?> type = packet.getClass();
        if (type != S24PacketBlockAction.class && type != S35PacketUpdateTileEntity.class
            && type != S33PacketUpdateSign.class
            && type != S0APacketUseBed.class
            && type != C12PacketUpdateSign.class) {
            return null;
        }
        if (handler instanceof NetHandlerPlayServer) {
            NetHandlerPlayServer h = (NetHandlerPlayServer) handler;
            World world = h.playerEntity == null ? null : h.playerEntity.worldObj;
            if (!YBounds.isCubic(world)) {
                return null;
            }
            if (type == S24PacketBlockAction.class && outsideShort(BlockAction.Y.getInt(packet))) {
                return copy(packet, new BlockAction(), BLOCK_ACTION);
            }
            if (type == S35PacketUpdateTileEntity.class && outsideShort(TileUpdate.Y.getInt(packet))) {
                return copy(packet, new TileUpdate(), TILE);
            }
            if (type == S33PacketUpdateSign.class && outsideShort(SignUpdate.Y.getInt(packet))) {
                return copy(packet, new SignUpdate(), SIGN);
            }
            if (type == S0APacketUseBed.class) {
                // Ваниль читает байт со знаком: 0…127 доходят как есть
                int y = UseBed.Y.getInt(packet);
                if (y < 0 || y > 127) {
                    return copy(packet, new UseBed(), BED);
                }
            }
            return null;
        }
        if (type == C12PacketUpdateSign.class && ExtPackets.clientCubic.getAsBoolean()
            && outsideShort(ClientSign.Y.getInt(packet))) {
            return copy(packet, new ClientSign(), CLIENT_SIGN);
        }
        return null;
    }

    /** Все поля ванильного пакета — в расширенный (он наследник ванильного) */
    private static Packet copy(Packet from, Packet to, int slot) {
        try {
            for (Field f : from.getClass()
                .getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    f.set(to, f.get(from));
                }
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        SENT.incrementAndGet(slot);
        return to;
    }

    /** Поле ванильного пакета по имени SRG (у этих полей нет имён MCP — в dev и в сборке одно имя) */
    static final class F {

        private final Field f;

        F(Class<?> owner, String name) {
            try {
                f = owner.getDeclaredField(name);
                f.setAccessible(true);
            } catch (NoSuchFieldException e) {
                throw new IllegalStateException(
                    "ExtendedHeight: field " + name + " not found in " + owner.getName(),
                    e);
            }
        }

        int getInt(Object o) {
            try {
                return f.getInt(o);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        Object get(Object o) {
            try {
                return f.get(o);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        void set(Object o, Object v) {
            try {
                f.set(o, v);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static void writeLines(PacketBuffer buf, String[] lines) throws IOException {
        for (int i = 0; i < 4; i++) {
            buf.writeStringToBuffer(lines[i]);
        }
    }

    private static String[] readLines(PacketBuffer buf) throws IOException {
        String[] lines = new String[4];
        for (int i = 0; i < 4; i++) {
            lines[i] = buf.readStringFromBuffer(15);
        }
        return lines;
    }

    /** 0x65: S24 (сундук, нотный блок, поршень) с y как int */
    public static class BlockAction extends S24PacketBlockAction implements ExtPackets.IExtPacket {

        static final Class<?> C = S24PacketBlockAction.class;
        static final F X = new F(C, "field_148876_a"), Y = new F(C, "field_148874_b"), Z = new F(C, "field_148875_c"),
            D1 = new F(C, "field_148872_d"), D2 = new F(C, "field_148873_e"), BLOCK = new F(C, "field_148871_f");

        public BlockAction() {}

        @Override
        public void readPacketData(PacketBuffer buf) throws IOException {
            X.set(this, buf.readInt());
            Y.set(this, buf.readInt());
            Z.set(this, buf.readInt());
            D1.set(this, (int) buf.readUnsignedByte());
            D2.set(this, (int) buf.readUnsignedByte());
            BLOCK.set(this, Block.getBlockById(buf.readVarIntFromBuffer() & 4095));
        }

        @Override
        public void writePacketData(PacketBuffer buf) throws IOException {
            buf.writeInt(X.getInt(this));
            buf.writeInt(Y.getInt(this));
            buf.writeInt(Z.getInt(this));
            buf.writeByte(D1.getInt(this));
            buf.writeByte(D2.getInt(this));
            buf.writeVarIntToBuffer(Block.getIdFromBlock((Block) BLOCK.get(this)) & 4095);
        }

        @Override
        public void processPacket(INetHandler handler) {
            RECEIVED.incrementAndGet(BLOCK_ACTION);
            super.processPacket(handler);
        }
    }

    /** 0x6C: S35 (тайл: спавнер, голова, маяк) с y как int */
    public static class TileUpdate extends S35PacketUpdateTileEntity implements ExtPackets.IExtPacket {

        static final Class<?> C = S35PacketUpdateTileEntity.class;
        static final F X = new F(C, "field_148863_a"), Y = new F(C, "field_148861_b"), Z = new F(C, "field_148862_c"),
            META = new F(C, "field_148859_d"), NBT = new F(C, "field_148860_e");

        public TileUpdate() {}

        @Override
        public void readPacketData(PacketBuffer buf) throws IOException {
            X.set(this, buf.readInt());
            Y.set(this, buf.readInt());
            Z.set(this, buf.readInt());
            META.set(this, (int) buf.readUnsignedByte());
            NBT.set(this, buf.readNBTTagCompoundFromBuffer());
        }

        @Override
        public void writePacketData(PacketBuffer buf) throws IOException {
            buf.writeInt(X.getInt(this));
            buf.writeInt(Y.getInt(this));
            buf.writeInt(Z.getInt(this));
            buf.writeByte((byte) META.getInt(this));
            buf.writeNBTTagCompoundToBuffer((net.minecraft.nbt.NBTTagCompound) NBT.get(this));
        }

        @Override
        public void processPacket(INetHandler handler) {
            RECEIVED.incrementAndGet(TILE);
            super.processPacket(handler);
        }
    }

    /** 0x6E: S33 (текст таблички) с y как int */
    public static class SignUpdate extends S33PacketUpdateSign implements ExtPackets.IExtPacket {

        static final Class<?> C = S33PacketUpdateSign.class;
        static final F X = new F(C, "field_149352_a"), Y = new F(C, "field_149350_b"), Z = new F(C, "field_149351_c"),
            LINES = new F(C, "field_149349_d");

        public SignUpdate() {}

        @Override
        public void readPacketData(PacketBuffer buf) throws IOException {
            X.set(this, buf.readInt());
            Y.set(this, buf.readInt());
            Z.set(this, buf.readInt());
            LINES.set(this, readLines(buf));
        }

        @Override
        public void writePacketData(PacketBuffer buf) throws IOException {
            buf.writeInt(X.getInt(this));
            buf.writeInt(Y.getInt(this));
            buf.writeInt(Z.getInt(this));
            writeLines(buf, (String[]) LINES.get(this));
        }

        @Override
        public void processPacket(INetHandler handler) {
            RECEIVED.incrementAndGet(SIGN);
            super.processPacket(handler);
        }
    }

    /** 0x6F: S0A (сон в кровати) с y как int */
    public static class UseBed extends S0APacketUseBed implements ExtPackets.IExtPacket {

        static final Class<?> C = S0APacketUseBed.class;
        static final F ID = new F(C, "field_149097_a"), X = new F(C, "field_149095_b"), Y = new F(C, "field_149096_c"),
            Z = new F(C, "field_149094_d");

        public UseBed() {}

        @Override
        public void readPacketData(PacketBuffer buf) throws IOException {
            ID.set(this, buf.readInt());
            X.set(this, buf.readInt());
            Y.set(this, buf.readInt());
            Z.set(this, buf.readInt());
        }

        @Override
        public void writePacketData(PacketBuffer buf) throws IOException {
            buf.writeInt(ID.getInt(this));
            buf.writeInt(X.getInt(this));
            buf.writeInt(Y.getInt(this));
            buf.writeInt(Z.getInt(this));
        }

        @Override
        public void processPacket(INetHandler handler) {
            RECEIVED.incrementAndGet(BED);
            super.processPacket(handler);
        }
    }

    /** 0x63: C12 (игрок дописал табличку) с y как int */
    public static class ClientSign extends C12PacketUpdateSign implements ExtPackets.IExtPacket {

        static final Class<?> C = C12PacketUpdateSign.class;
        static final F X = new F(C, "field_149593_a"), Y = new F(C, "field_149591_b"), Z = new F(C, "field_149592_c"),
            LINES = new F(C, "field_149590_d");

        public ClientSign() {}

        @Override
        public void readPacketData(PacketBuffer buf) throws IOException {
            X.set(this, buf.readInt());
            Y.set(this, buf.readInt());
            Z.set(this, buf.readInt());
            LINES.set(this, readLines(buf));
        }

        @Override
        public void writePacketData(PacketBuffer buf) throws IOException {
            buf.writeInt(X.getInt(this));
            buf.writeInt(Y.getInt(this));
            buf.writeInt(Z.getInt(this));
            writeLines(buf, (String[]) LINES.get(this));
        }

        @Override
        public void processPacket(INetHandler handler) {
            RECEIVED.incrementAndGet(CLIENT_SIGN);
            super.processPacket(handler);
        }
    }

    /** Самотест: y пакета по имени поля */
    public static int yOf(Packet p) {
        if (p instanceof S24PacketBlockAction) {
            return BlockAction.Y.getInt(p);
        }
        if (p instanceof S35PacketUpdateTileEntity) {
            return TileUpdate.Y.getInt(p);
        }
        if (p instanceof S33PacketUpdateSign) {
            return SignUpdate.Y.getInt(p);
        }
        if (p instanceof S0APacketUseBed) {
            return UseBed.Y.getInt(p);
        }
        if (p instanceof C12PacketUpdateSign) {
            return ClientSign.Y.getInt(p);
        }
        return Integer.MIN_VALUE;
    }

    /** Самотест: каждый пакет с y = 5 000 000 проходит запись и чтение; null — все совпали, иначе описание */
    public static String roundTripCheck() {
        int y = 5_000_000;
        String[] lines = { "a", "b", "c", "d" };
        StringBuilder bad = new StringBuilder();
        Packet[] in = { new S24PacketBlockAction(), new S35PacketUpdateTileEntity(), new S33PacketUpdateSign(),
            new S0APacketUseBed(), new C12PacketUpdateSign() };
        Packet[] out = { new BlockAction(), new TileUpdate(), new SignUpdate(), new UseBed(), new ClientSign() };
        BlockAction.BLOCK.set(in[0], net.minecraft.init.Blocks.chest);
        TileUpdate.NBT.set(in[1], new net.minecraft.nbt.NBTTagCompound());
        SignUpdate.LINES.set(in[2], lines);
        ClientSign.LINES.set(in[4], lines);
        F[] ys = { BlockAction.Y, TileUpdate.Y, SignUpdate.Y, UseBed.Y, ClientSign.Y };
        for (int k = 0; k < in.length; k++) {
            ys[k].set(in[k], y);
            Packet copy = ExtPackets.roundTrip(copy(in[k], out[k], k));
            if (yOf(copy) != y || copy.getClass() != out[k].getClass()) {
                bad.append(
                    out[k].getClass()
                        .getSimpleName())
                    .append(" y ")
                    .append(yOf(copy))
                    .append("; ");
            }
        }
        return bad.length() == 0 ? null : bad.toString();
    }
}

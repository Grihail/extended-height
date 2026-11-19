package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S01PacketJoinGame;
import net.minecraft.network.play.server.S07PacketRespawn;
import net.minecraft.network.play.server.S21PacketChunkData;
import net.minecraft.network.play.server.S26PacketMapChunkBulk;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.net.CubicPackets;
import io.github.extendedheight.net.SPacketCubicWorlds;

/** C5: таблица кубических измерений перед S01 и S07; ванильные S21/S26 в кубическом мире не уходят */
@Mixin(NetHandlerPlayServer.class)
public abstract class MixinNetHandlerPlayServerCubic {

    @Shadow
    @Final
    public NetworkManager netManager;
    @Shadow
    public EntityPlayerMP playerEntity;

    @Inject(method = "sendPacket", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void eh$cubicPackets(Packet packet, CallbackInfo ci) {
        if (packet instanceof S01PacketJoinGame || packet instanceof S07PacketRespawn) {
            SPacketCubicWorlds table = SPacketCubicWorlds.forServer();
            if (table != null) {
                netManager.scheduleOutboundPacket(table);
            }
            return;
        }
        if ((packet instanceof S21PacketChunkData || packet instanceof S26PacketMapChunkBulk) && playerEntity != null
            && playerEntity.worldObj != null
            && ((ICubicWorld) playerEntity.worldObj).eh$cubic() != null) {
            // Ванильная колонка несёт только окно 0…255 и путает «не загружено» с воздухом
            long n = CubicPackets.SENT.incrementAndGet(CubicPackets.DROPPED_VANILLA);
            if (n <= 3) {
                ExtendedHeightMod.LOG.info(
                    "Cubic world: vanilla chunk packet {} to {} dropped (cubes are sent by their own packets)",
                    packet.getClass()
                        .getSimpleName(),
                    playerEntity.getCommandSenderName());
            }
            ci.cancel();
        }
    }
}

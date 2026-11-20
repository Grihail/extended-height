package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.play.client.C15PacketClientSettings;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.core.ICubicPlayer;
import io.github.extendedheight.core.ICubicWorld;

/** C5: дальность клиента из C15; в кубическом мире ванильная очередь чанков игрока не шлётся (шлёт PlayerCubeMap) */
@Mixin(EntityPlayerMP.class)
public abstract class MixinEntityPlayerMPCubic implements ICubicPlayer {

    @Unique
    private int eh$clientView;

    @Override
    public int eh$clientViewDistance() {
        return eh$clientView;
    }

    /** Ваниль читает дальность клиента и ничего с ней не делает */
    @Inject(method = "func_147100_a", at = @At("HEAD"), require = 0, allow = 1)
    private void eh$clientSettings(C15PacketClientSettings packet, CallbackInfo ci) {
        eh$clientView = packet.func_149521_d();
    }

    /** Кубический мир: колонки и кубы шлёт PlayerCubeMap; очередь S26 пуста (isPlayerWatchingChunk — сразу) */
    @Inject(method = "onUpdate", at = @At("HEAD"), require = 0, allow = 1)
    private void eh$noVanillaChunks(CallbackInfo ci) {
        EntityPlayerMP self = (EntityPlayerMP) (Object) this;
        if (self.worldObj != null && ((ICubicWorld) self.worldObj).eh$cubic() != null && !self.loadedChunks.isEmpty()) {
            self.loadedChunks.clear();
        }
    }
}

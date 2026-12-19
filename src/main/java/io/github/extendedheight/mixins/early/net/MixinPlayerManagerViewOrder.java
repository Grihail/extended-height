package io.github.extendedheight.mixins.early.net;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.management.PlayerManager;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.util.ChunkCoordComparator;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.core.EhConfig;
import io.github.extendedheight.core.gen.ViewOrder;

/**
 * Новые чанки игрока в расширенном мире — по взгляду: в этом порядке они создаются и уходят в очередь отправки.
 * Приоритет 1100: Hodgepodge (throttleChunkGeneration) переписывает updatePlayerPertinentChunks целиком, с приоритетом
 * 1000 в переписанный метод не встать. В его версии компаратор один, а не два — отсюда require = 2.
 */
@Mixin(value = PlayerManager.class, priority = 1100)
public abstract class MixinPlayerManagerViewOrder {

    @Shadow
    @Final
    private WorldServer theWorldServer;

    @Redirect(
        method = { "addPlayer", "updatePlayerPertinentChunks" },
        at = @At(value = "NEW", target = "net/minecraftforge/common/util/ChunkCoordComparator"),
        require = 2,
        allow = 3)
    private ChunkCoordComparator eh$viewComparator(EntityPlayerMP player) {
        return EhConfig.viewFirst && !ExtendedHeight.getRange(theWorldServer)
            .isVanilla() ? new ViewOrder.ChunkComparator(player) : new ChunkCoordComparator(player);
    }
}

package io.github.extendedheight.mixins.early.net;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.play.server.S26PacketMapChunkBulk;
import net.minecraft.util.MathHelper;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.WorldServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.core.EhConfig;
import io.github.extendedheight.core.IViewPlayer;
import io.github.extendedheight.core.gen.ViewOrder;
import io.github.extendedheight.net.ChunkCodec;
import io.github.extendedheight.net.SPacketExtMapChunkBulk;

/** Начальная отправка чанков: расширенный bulk, его лимит чанков, тайлы всего диапазона, порядок по взгляду */
@Mixin(EntityPlayerMP.class)
public abstract class MixinEntityPlayerMP implements IViewPlayer {

    /** Пересортировка очереди не реже раза в столько тиков */
    @Unique
    private static final int EH_RESORT_TICKS = 10;

    @Unique
    private final double[] eh$velocity = new double[2];
    @Unique
    private double eh$lastX, eh$lastZ;
    @Unique
    private boolean eh$hasLast;
    /** Состояние на последней сортировке очереди: размер, чанк, направление, возраст */
    @Unique
    private int eh$sortedSize = -1, eh$sortedCx, eh$sortedCz, eh$sortAge;
    @Unique
    private double eh$sortedDx, eh$sortedDz;

    @Unique
    private HeightRange eh$range() {
        return ExtendedHeight.getRange(((EntityPlayerMP) (Object) this).worldObj);
    }

    @Override
    public double[] eh$velocity() {
        return eh$velocity;
    }

    /** Расширенный мир: сглаженная скорость и очередь отправки по взгляду (впереди — первыми) */
    @Inject(method = "onUpdate", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$viewOrder(CallbackInfo ci) {
        EntityPlayerMP self = (EntityPlayerMP) (Object) this;
        if (eh$range().isVanilla()) {
            return;
        }
        if (eh$hasLast) {
            eh$velocity[0] = 0.7 * eh$velocity[0] + 0.3 * (self.posX - eh$lastX);
            eh$velocity[1] = 0.7 * eh$velocity[1] + 0.3 * (self.posZ - eh$lastZ);
        }
        eh$lastX = self.posX;
        eh$lastZ = self.posZ;
        eh$hasLast = true;
        List<ChunkCoordIntPair> queue = self.loadedChunks;
        int size = queue.size();
        if (size < 2 || !EhConfig.viewFirst) {
            eh$sortedSize = size;
            return;
        }
        int cx = MathHelper.floor_double(self.posX) >> 4, cz = MathHelper.floor_double(self.posZ) >> 4;
        double[] dir = ViewOrder.direction(self, eh$velocity[0], eh$velocity[1]);
        double tx = dir[0] - eh$sortedDx, tz = dir[1] - eh$sortedDz;
        // Новые чанки в очереди, другой чанк под игроком, поворот больше ~11° или давно не сортировали
        if (size > eh$sortedSize || cx != eh$sortedCx
            || cz != eh$sortedCz
            || tx * tx + tz * tz > 0.04
            || ++eh$sortAge >= EH_RESORT_TICKS) {
            queue.removeIf(Objects::isNull);
            Collections.sort(queue, new ViewOrder.ChunkComparator(self));
            eh$sortedCx = cx;
            eh$sortedCz = cz;
            eh$sortedDx = dir[0];
            eh$sortedDz = dir[1];
            eh$sortAge = 0;
        }
        eh$sortedSize = queue.size();
    }

    /** Чанков на пакет: ваниль 5, в расширенных мирах — по лимиту кадра 5.A */
    @Redirect(
        method = "onUpdate",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/play/server/S26PacketMapChunkBulk;func_149258_c()I"),
        require = 1,
        allow = 1)
    private int eh$bulkLimit() {
        HeightRange range = eh$range();
        return range.isVanilla() ? S26PacketMapChunkBulk.func_149258_c()
            : ChunkCodec.maxChunksPerBulk(range.sectionCount());
    }

    @Redirect(
        method = "onUpdate",
        at = @At(value = "NEW", target = "net/minecraft/network/play/server/S26PacketMapChunkBulk"),
        require = 1,
        allow = 1)
    @SuppressWarnings({ "rawtypes", "unchecked" })
    private S26PacketMapChunkBulk eh$newBulk(List chunks) {
        return eh$range().isVanilla() ? new S26PacketMapChunkBulk(chunks) : new SPacketExtMapChunkBulk(chunks);
    }

    /** Тайлы, отправляемые с чанками: ваниль берёт y 0..256 */
    @Redirect(
        method = "onUpdate",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/WorldServer;func_147486_a(IIIIII)Ljava/util/List;"),
        require = 1,
        allow = 1)
    @SuppressWarnings("rawtypes")
    private List eh$tileEntities(WorldServer world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        HeightRange range = ExtendedHeight.getRange(world);
        if (!range.isVanilla()) {
            minY = range.minY;
            maxY = range.maxYExclusive();
        }
        return world.func_147486_a(minX, minY, minZ, maxX, maxY, maxZ);
    }
}

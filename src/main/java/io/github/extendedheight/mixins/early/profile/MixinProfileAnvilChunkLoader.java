package io.github.extendedheight.mixins.early.profile;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.extendedheight.core.GenProfiler;
import io.github.extendedheight.core.GenProfiler.Stage;

/** Профайлер: сохранение (NBT в главном потоке, запись в потоке IO) и загрузка с диска */
@Mixin(value = AnvilChunkLoader.class, priority = 2000)
public abstract class MixinProfileAnvilChunkLoader {

    private static final String READ = "Lnet/minecraft/world/chunk/storage/AnvilChunkLoader;readChunkFromNBT(Lnet/minecraft/world/World;Lnet/minecraft/nbt/NBTTagCompound;)Lnet/minecraft/world/chunk/Chunk;";

    @Inject(method = "saveChunk", at = @At("HEAD"), require = 0)
    private void eh$profSaveHead(World world, Chunk chunk, CallbackInfo ci) {
        GenProfiler.enter(Stage.SAVE_NBT);
    }

    @Inject(method = "saveChunk", at = @At("RETURN"), require = 0)
    private void eh$profSaveReturn(World world, Chunk chunk, CallbackInfo ci) {
        GenProfiler.exit(Stage.SAVE_NBT);
    }

    @Inject(method = "writeChunkNBTTags", at = @At("HEAD"), require = 0)
    private void eh$profWriteHead(CallbackInfo ci) {
        GenProfiler.enter(Stage.SAVE_IO);
    }

    @Inject(method = "writeChunkNBTTags", at = @At("RETURN"), require = 0)
    private void eh$profWriteReturn(CallbackInfo ci) {
        GenProfiler.exit(Stage.SAVE_IO);
    }

    @Inject(method = "loadChunk__Async", at = @At("HEAD"), remap = false, require = 0)
    private void eh$profDiskHead(World world, int x, int z, CallbackInfoReturnable<Object[]> cir) {
        GenProfiler.enter(Stage.DISK_LOAD);
    }

    @Inject(method = "loadChunk__Async", at = @At("RETURN"), remap = false, require = 0)
    private void eh$profDiskReturn(World world, int x, int z, CallbackInfoReturnable<Object[]> cir) {
        GenProfiler.exit(Stage.DISK_LOAD);
    }

    @Inject(
        method = "checkedReadChunkFromNBT__Async",
        at = @At(value = "INVOKE", target = READ, remap = true),
        remap = false,
        require = 0)
    private void eh$profReadBefore(World world, int x, int z, NBTTagCompound nbt,
        CallbackInfoReturnable<Object[]> cir) {
        GenProfiler.enter(Stage.NBT_READ);
    }

    @Inject(
        method = "checkedReadChunkFromNBT__Async",
        at = @At(value = "INVOKE", target = READ, shift = At.Shift.AFTER, remap = true),
        remap = false,
        require = 0)
    private void eh$profReadAfter(World world, int x, int z, NBTTagCompound nbt, CallbackInfoReturnable<Object[]> cir) {
        GenProfiler.exit(Stage.NBT_READ);
    }
}

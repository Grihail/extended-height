package io.github.extendedheight.mixins.early.profile;

import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.gen.ChunkProviderServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.extendedheight.core.GenProfiler;
import io.github.extendedheight.core.GenProfiler.Stage;

/** Профайлер: загрузка-генерация чанка и populate; priority 2000 — после миксинов мода */
@Mixin(value = ChunkProviderServer.class, priority = 2000)
public abstract class MixinProfileChunkProviderServer {

    private static final String ON_LOAD = "Lnet/minecraft/world/chunk/Chunk;onChunkLoad()V";
    private static final String POPULATE_CHUNK = "Lnet/minecraft/world/chunk/Chunk;populateChunk(Lnet/minecraft/world/chunk/IChunkProvider;Lnet/minecraft/world/chunk/IChunkProvider;II)V";
    private static final String LIGHT = "Lnet/minecraft/world/chunk/Chunk;func_150809_p()V";
    private static final String GEN_POPULATE = "Lnet/minecraft/world/chunk/IChunkProvider;populate(Lnet/minecraft/world/chunk/IChunkProvider;II)V";
    private static final String IWG = "Lcpw/mods/fml/common/registry/GameRegistry;generateWorld(IILnet/minecraft/world/World;Lnet/minecraft/world/chunk/IChunkProvider;Lnet/minecraft/world/chunk/IChunkProvider;)V";

    // ---- originalLoadChunk (Forge) ----

    @Inject(method = "originalLoadChunk", at = @At("HEAD"), remap = false, require = 0)
    private void eh$profLoadHead(int x, int z, CallbackInfoReturnable<Chunk> cir) {
        GenProfiler.enter(Stage.LOAD_GEN);
    }

    @Inject(method = "originalLoadChunk", at = @At("RETURN"), remap = false, require = 0)
    private void eh$profLoadReturn(int x, int z, CallbackInfoReturnable<Chunk> cir) {
        GenProfiler.exit(Stage.LOAD_GEN);
    }

    @Inject(
        method = "originalLoadChunk",
        at = @At(value = "INVOKE", target = ON_LOAD, remap = true),
        remap = false,
        require = 0)
    private void eh$profOnLoadBefore(int x, int z, CallbackInfoReturnable<Chunk> cir) {
        GenProfiler.enter(Stage.ON_LOAD);
    }

    @Inject(
        method = "originalLoadChunk",
        at = @At(value = "INVOKE", target = ON_LOAD, shift = At.Shift.AFTER, remap = true),
        remap = false,
        require = 0)
    private void eh$profOnLoadAfter(int x, int z, CallbackInfoReturnable<Chunk> cir) {
        GenProfiler.exit(Stage.ON_LOAD);
    }

    @Inject(
        method = "originalLoadChunk",
        at = @At(value = "INVOKE", target = POPULATE_CHUNK, remap = true),
        remap = false,
        require = 0)
    private void eh$profPopulateCheckBefore(int x, int z, CallbackInfoReturnable<Chunk> cir) {
        GenProfiler.enter(Stage.POPULATE_CHECK);
    }

    @Inject(
        method = "originalLoadChunk",
        at = @At(value = "INVOKE", target = POPULATE_CHUNK, shift = At.Shift.AFTER, remap = true),
        remap = false,
        require = 0)
    private void eh$profPopulateCheckAfter(int x, int z, CallbackInfoReturnable<Chunk> cir) {
        GenProfiler.exit(Stage.POPULATE_CHECK);
    }

    // ---- populate ----

    @Inject(method = "populate", at = @At(value = "INVOKE", target = LIGHT), require = 0)
    private void eh$profLightBefore(IChunkProvider provider, int x, int z, CallbackInfo ci) {
        GenProfiler.enter(Stage.LIGHT_POPULATE_PRE);
    }

    @Inject(method = "populate", at = @At(value = "INVOKE", target = LIGHT, shift = At.Shift.AFTER), require = 0)
    private void eh$profLightAfter(IChunkProvider provider, int x, int z, CallbackInfo ci) {
        GenProfiler.exit(Stage.LIGHT_POPULATE_PRE);
    }

    @Inject(method = "populate", at = @At(value = "INVOKE", target = GEN_POPULATE), require = 0)
    private void eh$profGenBefore(IChunkProvider provider, int x, int z, CallbackInfo ci) {
        GenProfiler.enter(Stage.POPULATE_GEN);
    }

    @Inject(method = "populate", at = @At(value = "INVOKE", target = GEN_POPULATE, shift = At.Shift.AFTER), require = 0)
    private void eh$profGenAfter(IChunkProvider provider, int x, int z, CallbackInfo ci) {
        GenProfiler.exit(Stage.POPULATE_GEN);
    }

    @Inject(method = "populate", at = @At(value = "INVOKE", target = IWG, remap = false), require = 0)
    private void eh$profIwgBefore(IChunkProvider provider, int x, int z, CallbackInfo ci) {
        GenProfiler.enter(Stage.POPULATE_IWG);
    }

    @Inject(
        method = "populate",
        at = @At(value = "INVOKE", target = IWG, shift = At.Shift.AFTER, remap = false),
        require = 0)
    private void eh$profIwgAfter(IChunkProvider provider, int x, int z, CallbackInfo ci) {
        GenProfiler.exit(Stage.POPULATE_IWG);
    }
}

package io.github.extendedheight.mixins.early.client;

import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.shader.TesselatorVertexState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.core.IRendererWait;

/** C7: ожидание соседних кубов хранится в самом рендерере, а не в общей карте */
@Mixin(WorldRenderer.class)
public abstract class MixinWorldRendererWait implements IRendererWait {

    @Unique
    private long eh$since;
    @Unique
    private int eh$frame = -1;
    @Unique
    private boolean eh$wait;

    @Override
    public long eh$waitSince() {
        return eh$since;
    }

    @Override
    public void eh$setWaitSince(long since) {
        eh$since = since;
    }

    @Override
    public int eh$checkFrame() {
        return eh$frame;
    }

    @Override
    public boolean eh$checkWait() {
        return eh$wait;
    }

    @Override
    public void eh$setCheck(int frame, boolean wait) {
        eh$frame = frame;
        eh$wait = wait;
    }

    @Unique
    private int eh$empty;

    @Override
    public int eh$emptyCheck() {
        return eh$empty;
    }

    @Override
    public void eh$setEmptyCheck(int result) {
        eh$empty = result;
    }

    @Shadow
    private boolean isInitialized;
    @Shadow
    private TesselatorVertexState vertexState;
    @Shadow
    public boolean needsUpdate;
    @Shadow
    public boolean[] skipRenderPass;

    @Override
    public void eh$builtEmpty() {
        needsUpdate = false;
        skipRenderPass[0] = true;
        skipRenderPass[1] = true;
        vertexState = null;
        isInitialized = true;
    }

    /** Новая пометка (сдвиг, правка блока) — итог проверки «геометрии нет» устарел */
    @Inject(method = "markDirty", at = @At("HEAD"), require = 0)
    private void eh$resetEmpty(CallbackInfo ci) {
        eh$empty = 0;
        eh$frame = -1;
    }
}

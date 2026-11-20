package io.github.extendedheight.mixins.early.client;

import net.minecraft.client.renderer.WorldRenderer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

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
}

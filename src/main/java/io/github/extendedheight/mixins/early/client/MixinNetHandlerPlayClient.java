package io.github.extendedheight.mixins.early.client;

import java.util.Collections;
import java.util.Map;

import net.minecraft.client.network.NetHandlerPlayClient;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.core.IClientCubicTable;
import io.github.extendedheight.core.IClientHeightTable;

/** Сохраняет таблицу высот этого соединения ({@link IClientHeightTable}) и кубические измерения (C5) */
@Mixin(NetHandlerPlayClient.class)
public abstract class MixinNetHandlerPlayClient implements IClientHeightTable, IClientCubicTable {

    @Unique
    private volatile Map<Integer, HeightRange> eh$heightTable = Collections.emptyMap();
    @Unique
    private volatile Map<Integer, Integer> eh$cubicTable = Collections.emptyMap();
    @Unique
    private volatile int eh$cubicVertical = 8;

    @Override
    public Map<Integer, HeightRange> eh$getHeightTable() {
        return eh$heightTable;
    }

    @Override
    public void eh$setHeightTable(Map<Integer, HeightRange> table) {
        eh$heightTable = table;
    }

    @Override
    public Map<Integer, Integer> eh$getCubicTable() {
        return eh$cubicTable;
    }

    @Override
    public int eh$getCubicVertical() {
        return eh$cubicVertical;
    }

    @Override
    public void eh$setCubicTable(Map<Integer, Integer> table, int vertical) {
        eh$cubicTable = table;
        eh$cubicVertical = vertical;
    }
}

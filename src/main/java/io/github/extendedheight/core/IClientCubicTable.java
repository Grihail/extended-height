package io.github.extendedheight.core;

import java.util.Map;

/** C5: duck-интерфейс NetHandlerPlayClient — кубические измерения сервера и его вертикальная дальность */
public interface IClientCubicTable {

    /** Измерение → степень предела Y */
    Map<Integer, Integer> eh$getCubicTable();

    int eh$getCubicVertical();

    void eh$setCubicTable(Map<Integer, Integer> table, int vertical);
}

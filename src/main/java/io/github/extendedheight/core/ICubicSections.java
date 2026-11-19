package io.github.extendedheight.core;

/** Менеджер секций Angelica (через миксин): создан ли он для кубического мира и сброс копии куба */
public interface ICubicSections {

    /** Менеджер кубического мира: секции — кубы, колонки не добавляются */
    boolean eh$cubicSections();

    /** Сбросить кешированную копию куба (пришёл или ушёл) */
    void eh$invalidateCube(int cx, int cy, int cz);
}

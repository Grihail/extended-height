package io.github.extendedheight.core;

/** C7: рендерер кубического мира — начало ожидания соседей и проверка этого кадра (поля в WorldRenderer) */
public interface IRendererWait {

    long eh$waitSince();

    void eh$setWaitSince(long since);

    /** Кадр, в котором проверка уже сделана */
    int eh$checkFrame();

    /** Итог проверки кадра: рендерер ждёт */
    boolean eh$checkWait();

    void eh$setCheck(int frame, boolean wait);
}

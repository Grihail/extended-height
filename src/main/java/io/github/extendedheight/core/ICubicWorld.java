package io.github.extendedheight.core;

/** Duck-интерфейс World: состояние кубического мира (тип Object — ванильные миры не грузят классы core/cubic) */
public interface ICubicWorld {

    /** CubicWorld (сервер), ClientCubicWorld (клиент) или null для некубических миров */
    Object eh$cubic();

    /** C5: клиентский мир становится кубическим до создания провайдера чанков; пределы y — пределы мира */
    void eh$setCubic(Object cubic, int minY, int maxYExcl);

    /** Нижний допустимый y мира (диапазон или предел кубического мира) */
    int eh$yMin();

    /** Верхний допустимый y мира, не включительно */
    int eh$yMaxExcl();
}

package io.github.extendedheight.core;

/** Duck-интерфейс World: состояние кубического мира (тип Object — ванильные миры не грузят классы core/cubic) */
public interface ICubicWorld {

    /** CubicWorld или null для некубических миров */
    Object eh$cubic();
}

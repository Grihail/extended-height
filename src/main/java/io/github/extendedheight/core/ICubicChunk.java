package io.github.extendedheight.core;

/** Duck-интерфейс Chunk: колонка кубического мира (тип Object — ванильные чанки не грузят классы core/cubic) */
public interface ICubicChunk {

    /** CubicColumn или null для некубических чанков */
    Object eh$cubic();
}

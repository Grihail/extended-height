package io.github.extendedheight.core;

/** C5: игрок сервера — дальность прорисовки клиента из C15 (ваниль её не хранит) */
public interface ICubicPlayer {

    /** Дальность клиента в чанках; 0 — ещё не пришла */
    int eh$clientViewDistance();
}

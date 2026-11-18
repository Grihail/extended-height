package io.github.extendedheight.core;

/** Игрок сервера со сглаженной скоростью по горизонтали: для порядка чанков по взгляду */
public interface IViewPlayer {

    /** {скорость по x, скорость по z}, блоков за тик */
    double[] eh$velocity();
}

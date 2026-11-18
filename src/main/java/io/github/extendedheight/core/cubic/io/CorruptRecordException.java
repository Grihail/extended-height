package io.github.extendedheight.core.cubic.io;

import java.io.IOException;

/** Битая запись области: CRC, чужие координаты, длина или распаковка */
public final class CorruptRecordException extends IOException {

    private static final long serialVersionUID = 1L;

    /** Сырые байты записи (заголовок и данные) для папки corrupt/; может быть null */
    public final byte[] raw;

    public CorruptRecordException(String message, byte[] raw) {
        super(message);
        this.raw = raw;
    }
}

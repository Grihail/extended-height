package io.github.extendedheight.api.gen;

import io.github.extendedheight.core.cubic.gen.CubeDecorators;

/** Регистрация украшения чужих кубических миров, <b>экспериментальное API</b>; правила — api-guide.md */
public final class CubicDecorators {

    private CubicDecorators() {}

    /** Звать до загрузки миров (init/postInit); id уникален, лучше «modid:имя» */
    public static void register(String id, ICubicDecorator decorator) {
        CubeDecorators.register(id, decorator);
    }
}

package io.github.extendedheight.core;

import java.util.Map;

import cpw.mods.fml.relauncher.IFMLLoadingPlugin;

/**
 * Coremod без трансформеров: конструктор coremod — единственное место раньше, чем другие моды выбирают свои ранние
 * миксины по своим настройкам (сейчас — {@link HodgepodgeOverrides}).
 */
@IFMLLoadingPlugin.MCVersion("1.7.10")
@IFMLLoadingPlugin.Name("ExtendedHeightCore")
public final class EhLoadingPlugin implements IFMLLoadingPlugin {

    public EhLoadingPlugin() {
        HodgepodgeOverrides.apply();
    }

    @Override
    public String[] getASMTransformerClass() {
        return null;
    }

    @Override
    public String getModContainerClass() {
        return null;
    }

    @Override
    public String getSetupClass() {
        return null;
    }

    @Override
    public void injectData(Map<String, Object> data) {}

    @Override
    public String getAccessTransformerClass() {
        return null;
    }
}

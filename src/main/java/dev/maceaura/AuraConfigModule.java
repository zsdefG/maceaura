package dev.maceaura;

import com.google.gson.JsonObject;
import dev.macekill.api.ConfigJson;
import dev.macekill.api.ConfigModule;
import dev.macekill.api.NightXTab;

/** MaceAura's module config codec: every Aura NightX setting lives in its tab. */
final class AuraConfigModule implements ConfigModule {

    static final String MODULE_ID = "maceaura";

    private final NightXTab tab;

    AuraConfigModule(NightXTab tab) {
        this.tab = tab;
    }

    @Override
    public String id() {
        return MODULE_ID;
    }

    @Override
    public String displayName() {
        return "MaceAura";
    }

    @Override
    public void validateContent(JsonObject content) {
        ConfigJson.validateTabContent(content);
    }

    @Override
    public JsonObject exportContent() {
        return ConfigJson.tabContent(tab);
    }

    @Override
    public int importContent(JsonObject content) {
        return ConfigJson.applyTabContent(tab, content);
    }
}

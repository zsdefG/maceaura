package dev.maceaura;

import dev.macekill.api.NightXTab;
import dev.macekill.api.SettingGroup;

import java.util.List;

/** The Aura tab of the shared NightX screen; it is nothing but the settings table. */
final class AuraTab implements NightXTab {

    private final AuraSettings settings;

    AuraTab(AuraSettings settings) {
        this.settings = settings;
    }

    @Override
    public String id() {
        return "maceaura";
    }

    @Override
    public String title() {
        return "MaceAura";
    }

    @Override
    public List<SettingGroup> groups() {
        return settings.groups();
    }

    @Override
    public boolean addon() {
        return true;
    }
}

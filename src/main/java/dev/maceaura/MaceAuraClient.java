package dev.maceaura;

import com.mojang.blaze3d.platform.InputConstants;
import dev.macekill.api.MaceApi;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;

/**
 * Entry point: checks the API, then installs the tab, the events and the HUD.
 *
 * <p>Every step is guarded by {@link MaceApi#isCompatible(int)} and wrapped so that a missing or
 * older MaceKill leaves the client running with a log line and no Aura - the fabric.mod.json
 * dependency already refuses to load us against an older MaceKill, and this is the second net for
 * the case where the loader is bypassed.</p>
 */
public final class MaceAuraClient implements ClientModInitializer {

    /** API surface this build was compiled against. */
    private static final int REQUIRED_API = 2;

    private static AuraSettings settings;
    private static MaceAura core;

    /** Toggles {@code settings.enabled}; registered as a real key mapping so the key works outside the GUI. */
    public static final KeyMapping TOGGLE_KEY = new KeyMapping("key.maceaura.toggle",
            InputConstants.UNKNOWN.getValue(), "category.maceaura");

    /** The binding as shown and edited in the screen; kept in sync with {@link #TOGGLE_KEY}. */
    public static InputConstants.Key toggleBinding = InputConstants.UNKNOWN;

    @Override
    public void onInitializeClient() {
        if (!MaceApi.isCompatible(REQUIRED_API)) {
            System.err.println("[MaceAura] MaceKill NightX API v" + REQUIRED_API
                    + " is required; Aura stays disabled");
            return;
        }
        try {
            start();
        } catch (RuntimeException | LinkageError error) {
            System.err.println("[MaceAura] initialisation failed, Aura disabled: " + error);
            core = null;
        }
    }

    private static void start() {
        KeyBindingHelper.registerKeyBinding(TOGGLE_KEY);
        settings = new AuraSettings();
        NightXUi ui = new NightXUi(settings);
        core = new MaceAura(settings, ui);
        AuraCommands commands = new AuraCommands(settings, core);

        AuraTab tab = new AuraTab(settings);
        MaceApi.registerTab(tab);
        MaceApi.registerConfigModule(new AuraConfigModule(tab));
        String version = net.fabricmc.loader.api.FabricLoader.getInstance()
                .getModContainer("maceaura")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("dev");
        MaceApi.registerAddon("MaceAura", version);
        MaceApi.hud().register2D(ui::render2D);
        MaceApi.hud().register3D((poseStack, camera, tickDelta) -> ui.render3D());
        // Single subscription point (t22/#1): ChargeRunner owns tick/send/attack/correction.
        new ChargeRunner(core).install();
        MaceApi.commands().register(commands.stats());
        MaceApi.commands().register(commands.reset());
        MaceApi.commands().register(commands.config());

        System.out.println("[MaceAura] NightX API v" + MaceApi.API_VERSION + " ready; tab registered");
    }

    static AuraSettings settings() {
        return settings;
    }

    static MaceAura core() {
        return core;
    }

    /** Keeps the {@link Setting} import used by the settings table honest at compile time. */
    static int settingsRows() {
        int rows = 0;
        if (settings != null) {
            for (var group : settings.groups()) {
                rows += group.settings().size();
            }
        }
        return rows;
    }
}

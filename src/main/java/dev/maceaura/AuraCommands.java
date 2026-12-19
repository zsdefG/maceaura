package dev.maceaura;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.macekill.api.ConfigEngine;
import dev.macekill.api.MaceApi;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * {@code /mace stats} and {@code /mace reset}, registered into MaceKill's shared command tree.
 *
 * <p>The output is the TAB-style table from 1.9.6: header row, rule, right-aligned value columns,
 * printed into chat rather than into a floating panel.</p>
 */
final class AuraCommands {

    private static final SuggestionProvider<FabricClientCommandSource> CONFIG_FILE_SUGGESTIONS =
            AuraCommands::suggestConfigFiles;

    private final AuraSettings settings;
    private final MaceAura core;

    AuraCommands(AuraSettings settings, MaceAura core) {
        this.settings = settings;
        this.core = core;
    }

    LiteralArgumentBuilder<FabricClientCommandSource> stats() {
        return LiteralArgumentBuilder.<FabricClientCommandSource>literal("stats")
                .executes(context -> {
                    print();
                    return 1;
                });
    }

    LiteralArgumentBuilder<FabricClientCommandSource> reset() {
        return LiteralArgumentBuilder.<FabricClientCommandSource>literal("reset")
                .executes(context -> {
                    core.stats().reset();
                    say("MaceAura 统计已重置");
                    return 1;
                });
    }

    /**
     * {@code /mace config save <file>} / {@code /mace config load <file>} - saves or loads only
     * MaceAura's own settings in {@code config/Mace_config}. Registered from this project; the
     * folder and file codec are shared through MaceKill's API.
     */
    LiteralArgumentBuilder<FabricClientCommandSource> config() {
        return LiteralArgumentBuilder.<FabricClientCommandSource>literal("config")
                .executes(context -> {
                    say("用法：/mace config save <文件名> | load <文件名> | list"
                            + "（文件位于 config/" + dev.macekill.api.ConfigManager.FOLDER_NAME
                            + "，只保存/加载 MaceAura 模块；load 前自动备份当前设置）", ChatFormatting.GRAY);
                    return 1;
                })
                .then(ClientCommandManager.literal("list")
                        .executes(context -> configList()))
                .then(ClientCommandManager.literal("save")
                        .then(ClientCommandManager.argument("name", StringArgumentType.greedyString())
                                .suggests(CONFIG_FILE_SUGGESTIONS)
                                .executes(context -> configSave(StringArgumentType.getString(context, "name")))))
                .then(ClientCommandManager.literal("load")
                        .then(ClientCommandManager.argument("name", StringArgumentType.greedyString())
                                .suggests(CONFIG_FILE_SUGGESTIONS)
                                .executes(context -> configLoad(StringArgumentType.getString(context, "name")))));
    }

    private int configList() {
        List<ConfigEngine.ConfigFileInfo> files = MaceApi.configFiles();
        if (files.isEmpty()) {
            say("还没有配置文件（config/" + dev.macekill.api.ConfigManager.FOLDER_NAME + "）");
            return 1;
        }
        say("Mace_config 配置文件（" + files.size() + " 个）：");
        for (ConfigEngine.ConfigFileInfo info : files) {
            say(" - " + info.fileName() + " [" + info.kindLabel() + "] " + info.summary());
        }
        return 1;
    }

    private static CompletableFuture<Suggestions> suggestConfigFiles(
            CommandContext<FabricClientCommandSource> context, SuggestionsBuilder builder) {
        String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
        for (ConfigEngine.ConfigFileInfo info : MaceApi.configFiles()) {
            if (info.fileName().toLowerCase(Locale.ROOT).startsWith(remaining)) {
                builder.suggest(info.fileName());
            }
        }
        return builder.buildFuture();
    }

    private int configSave(String rawName) {
        try {
            say(MaceApi.saveModuleConfig(AuraConfigModule.MODULE_ID, rawName), ChatFormatting.GREEN);
            return 1;
        } catch (RuntimeException exception) {
            say("保存失败：" + exception.getMessage(), ChatFormatting.RED);
            return 0;
        }
    }

    private int configLoad(String rawName) {
        try {
            say(MaceApi.loadModuleConfig(AuraConfigModule.MODULE_ID, rawName), ChatFormatting.GREEN);
            return 1;
        } catch (RuntimeException exception) {
            say("加载失败：" + exception.getMessage(), ChatFormatting.RED);
            return 0;
        }
    }

    private void print() {
        MaceStats stats = core.stats();
        say("MaceAura 会话统计");
        say(String.format(Locale.ROOT, "%-10s  %8s  %4s", "名称", "数值", "单位"));
        say("-----------------------------------");
        row("smash", Integer.toString(stats.swings()), "次");
        row("命中", Integer.toString(stats.hits()), "次");
        row("空刀", Integer.toString(stats.misses()), "次");
        row("命中率", stats.hitRate(), "%");
        row("平均下落", String.format(Locale.ROOT, "%.1f", stats.averageFall()), "格");
        row("服务端纠正", Integer.toString(stats.corrections()), "次");
        row("估算 DPS", String.format(Locale.ROOT, "%.1f", stats.estimatedDps()), "-");
        row("会话时长", Long.toString(stats.sessionSeconds()), "秒");
        say("-----------------------------------");
        if (!settings.stats) {
            say("注意：stats 开关已关闭，数字不会继续累计");
        }
    }

    private void row(String name, String value, String unit) {
        say(String.format(Locale.ROOT, "%-10s  %8s  %4s", name, value, unit));
    }

    private void say(String text) {
        say(text, ChatFormatting.RESET);
    }

    private void say(String text, ChatFormatting formatting) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            minecraft.player.displayClientMessage(Component.literal(text).withStyle(formatting), false);
        }
    }
}

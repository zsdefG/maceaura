package dev.maceaura;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * {@code /mace stats} and {@code /mace reset}, registered into MaceKill's shared command tree.
 *
 * <p>The output is the TAB-style table from 1.9.6: header row, rule, right-aligned value columns,
 * printed into chat rather than into a floating panel.</p>
 */
final class AuraCommands {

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
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            minecraft.player.displayClientMessage(Component.literal(text), false);
        }
    }
}

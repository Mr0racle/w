package org.texboobcat.wcpu.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import org.texboobcat.wcpu.Lang;
import org.texboobcat.wcpu.SpecialRules;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

// /wcpu special: the deep per-mod rules that are never on by default.
//   /wcpu special                list the rules and which are on
//   /wcpu special enable <id>    switch a rule on (takes effect after a restart)
//   /wcpu special disable <id>   switch it off (also after a restart)
final class WcpuSpecialCommand {

    private static final String RULE = "rule";

    private WcpuSpecialCommand() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("special")
            .executes(ctx -> list(ctx.getSource()))
            .then(Commands.literal("enable")
                .then(Commands.argument(RULE, StringArgumentType.word())
                    .suggests(WcpuSpecialCommand::suggestRules)
                    .executes(ctx -> set(ctx, true))))
            .then(Commands.literal("disable")
                .then(Commands.argument(RULE, StringArgumentType.word())
                    .suggests(WcpuSpecialCommand::suggestRules)
                    .executes(ctx -> set(ctx, false))));
    }

    private static CompletableFuture<Suggestions> suggestRules(CommandContext<CommandSourceStack> ctx,
                                                               SuggestionsBuilder builder) {
        return SharedSuggestionProvider.suggest(
            SpecialRules.all().stream().map(SpecialRules.Rule::id).toList(), builder);
    }

    static int list(CommandSourceStack source) {
        WcpuReport.send(source, WcpuReport.header("special rules"));
        if (SpecialRules.all().isEmpty()) {
            WcpuReport.send(source, WcpuReport.text(Lang.t("There are no special rules in this version."),
                ChatFormatting.GRAY));
            return 0;
        }
        for (SpecialRules.Rule rule : SpecialRules.all()) {
            boolean on = SpecialRules.enabled(rule.id());
            WcpuReport.send(source, WcpuReport.text(rule.id() + " ", ChatFormatting.WHITE)
                .append(WcpuReport.flag(on))
                .append(WcpuReport.text(" [" + rule.mod() + "]", ChatFormatting.DARK_AQUA)));
            WcpuReport.send(source, WcpuReport.text("  " + rule.description(), ChatFormatting.GRAY));
        }
        WcpuReport.send(source, WcpuReport.text(
            Lang.t("Changes apply after a restart. /wcpu special enable|disable <id>"), ChatFormatting.DARK_GRAY));
        return SpecialRules.all().size();
    }

    private static int set(CommandContext<CommandSourceStack> ctx, boolean on) {
        CommandSourceStack source = ctx.getSource();
        String id = StringArgumentType.getString(ctx, RULE);
        if (SpecialRules.find(id) == null) {
            WcpuReport.send(source, WcpuReport.text(Lang.f("✘ Unknown rule '%s'.", id), ChatFormatting.RED));
            return 0;
        }
        try {
            if (!SpecialRules.setEnabled(id, on)) {
                WcpuReport.send(source, WcpuReport.text(Lang.f("Rule %s is already %s.", id,
                    Lang.t(on ? "on" : "off")), ChatFormatting.YELLOW));
                return 0;
            }
        } catch (IOException failure) {
            WcpuReport.send(source, WcpuReport.text(Lang.f("✘ Could not save the rule file: %s",
                failure.getMessage()), ChatFormatting.RED));
            return 0;
        }
        WcpuReport.send(source, WcpuReport.text(Lang.f("✔ Rule %s is now %s. Restart the server to apply it.",
            id, Lang.t(on ? "on" : "off")), ChatFormatting.GREEN));
        return 1;
    }
}

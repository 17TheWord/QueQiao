package com.github.theword.queqiao.command;

import io.github.theword.queqiao.core.command.ArgumentSpec;
import io.github.theword.queqiao.core.command.CommandExecutionContext;
import io.github.theword.queqiao.core.command.CommandNode;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandNode;
import net.minecraft.command.ICommandSender;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 把动态定义映射到旧版命令 API 的帮助与补全。执行仍由原有 CommandEvent 广播。
 */
final class DynamicCommandSupport {

    private DynamicCommandSupport() {
    }

    static DynamicCommandDefinition find(List<DynamicCommandDefinition> definitions, String[] args) {
        if (args.length == 0) {
            return null;
        }
        for (DynamicCommandDefinition definition : definitions) {
            if (definition.getName().equalsIgnoreCase(args[0])) {
                return definition;
            }
        }
        return null;
    }

    static void attach(CommandNode<ICommandSender> root, List<DynamicCommandDefinition> definitions, Logger logger) {
        for (DynamicCommandDefinition definition : definitions) {
            root.addChild(createNode(definition, definition.getRoot(), logger));
        }
    }

    private static CommandNode<ICommandSender> createNode(
            DynamicCommandDefinition definition, DynamicCommandNode node, Logger logger) {
        CommandNode<ICommandSender> command = new CommandNode<ICommandSender>(logger, node.getArguments()) {
            @Override
            public String getName() {
                return node.getName();
            }

            @Override
            public String getDescription() {
                return node.getDescription();
            }

            @Override
            public boolean isListed() {
                return definition.isListed();
            }

            @Override
            public boolean requiresPermission() {
                return definition.isRequiresPermission();
            }

            @Override
            public boolean isSilent() {
                return true;
            }

            @Override
            protected void onExecute(CommandExecutionContext<ICommandSender> context, List<String> args) {
                // 动态命令不由平台处理业务。
            }
        };
        for (DynamicCommandNode child : node.getChildren()) {
            command.addChild(createNode(definition, child, logger));
        }
        return command;
    }

    static List<String> completeArguments(
            DynamicCommandDefinition definition, ForgeCommandContext context, String[] args) {
        if (definition == null || !definition.isListed() || args.length < 2
                || (definition.isRequiresPermission() && !context.hasPermission(definition.getName()))) {
            return Collections.emptyList();
        }
        DynamicCommandNode node = definition.getRoot();
        int consumedArguments = 0;
        for (int i = 1; i < args.length - 1; i++) {
            if (node.getChildren().isEmpty()) {
                consumedArguments++;
                continue;
            }
            DynamicCommandNode child = findChild(node, args[i]);
            if (child == null) {
                return Collections.emptyList();
            }
            node = child;
        }
        List<ArgumentSpec> arguments = node.getArguments();
        if (consumedArguments >= arguments.size()) {
            return Collections.emptyList();
        }

        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        List<String> suggestions = new ArrayList<>();
        for (String suggestion : arguments.get(consumedArguments).getSuggestions()) {
            if (suggestion.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                suggestions.add(suggestion);
            }
        }
        return suggestions;
    }

    private static DynamicCommandNode findChild(DynamicCommandNode node, String name) {
        for (DynamicCommandNode child : node.getChildren()) {
            if (child.getName().equalsIgnoreCase(name)) {
                return child;
            }
        }
        return null;
    }
}

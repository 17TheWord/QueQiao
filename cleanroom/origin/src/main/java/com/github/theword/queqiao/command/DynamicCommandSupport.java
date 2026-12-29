package com.github.theword.queqiao.command;

import io.github.theword.queqiao.core.command.ArgumentSpec;
import io.github.theword.queqiao.core.command.ArgumentType;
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

    static boolean isValidInvocation(DynamicCommandDefinition definition, String[] args) {
        DynamicCommandNode node = definition.getRoot();
        int index = 1;
        while (!node.getChildren().isEmpty()) {
            if (index == args.length) {
                return false;
            }
            node = findChild(node, args[index++]);
            if (node == null) {
                return false;
            }
        }

        for (ArgumentSpec argument : node.getArguments()) {
            index = consumeArgument(argument, args, index, args.length);
            if (index < 0) {
                return false;
            }
        }
        return index == args.length;
    }

    private static int consumeArgument(ArgumentSpec argument, String[] args, int index, int limit) {
        if (index >= limit || args[index].isEmpty()) {
            return -1;
        }
        if (argument.getType() == ArgumentType.GREEDY_STRING) {
            return limit;
        }
        String token = args[index];
        if (argument.getType() == ArgumentType.STRING && (token.charAt(0) == '"' || token.charAt(0) == '\'')) {
            char quote = token.charAt(0);
            boolean escaped = false;
            for (int i = index; i < limit; i++) {
                String part = args[i];
                for (int j = i == index ? 1 : 0; j < part.length(); j++) {
                    char current = part.charAt(j);
                    if (escaped) {
                        if (current != quote && current != '\\') {
                            return -1;
                        }
                        escaped = false;
                    } else if (current == '\\') {
                        escaped = true;
                    } else if (current == quote) {
                        return j == part.length() - 1 ? i + 1 : -1;
                    }
                }
                if (escaped) {
                    return -1;
                }
            }
            return -1;
        }
        for (int i = 0; i < token.length(); i++) {
            // 与 Brigadier StringReader.isAllowedInUnquotedString 保持一致。
            char c = token.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.' || c == '+')) {
                return -1;
            }
        }
        return index + 1;
    }

    static List<String> completeArguments(
            DynamicCommandDefinition definition, ForgeCommandContext context, String[] args) {
        if (definition == null || !definition.isListed() || args.length < 2
                || (definition.isRequiresPermission() && !context.hasPermission(definition.getName()))) {
            return Collections.emptyList();
        }
        DynamicCommandNode node = definition.getRoot();
        int inputIndex = 1;
        while (inputIndex < args.length - 1 && !node.getChildren().isEmpty()) {
            node = findChild(node, args[inputIndex++]);
            if (node == null) {
                return Collections.emptyList();
            }
        }

        int consumedArguments = 0;
        while (inputIndex < args.length - 1) {
            if (consumedArguments >= node.getArguments().size()) {
                return Collections.emptyList();
            }
            ArgumentSpec argument = node.getArguments().get(consumedArguments);
            if (argument.getType() == ArgumentType.GREEDY_STRING) {
                return Collections.emptyList();
            }
            inputIndex = consumeArgument(argument, args, inputIndex, args.length - 1);
            if (inputIndex < 0) {
                return Collections.emptyList();
            }
            consumedArguments++;
        }

        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        if (!node.getChildren().isEmpty()) {
            for (DynamicCommandNode child : node.getChildren()) {
                if (child.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    result.add(child.getName());
                }
            }
            return result;
        }
        List<ArgumentSpec> arguments = node.getArguments();
        if (consumedArguments < arguments.size()) {
            for (String suggestion : arguments.get(consumedArguments).getSuggestions()) {
                if (suggestion.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    result.add(suggestion);
                }
            }
        }
        return result;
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

package com.github.theword.queqiao.command;

import io.github.theword.queqiao.core.command.ArgumentSpec;
import io.github.theword.queqiao.core.command.ArgumentType;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * 动态命令匹配与补全辅助
 *
 * <p>供 Bukkit / Velocity 这类由平台命令执行器自行处理参数的命令入口使用。
 */
final class DynamicCommandSupport {

    private DynamicCommandSupport() {
    }

    static DynamicCommandDefinition find(List<DynamicCommandDefinition> definitions, String[] args) {
        if (definitions == null || args == null || args.length == 0) {
            return null;
        }
        for (DynamicCommandDefinition definition : definitions) {
            if (definition != null && definition.getName().equalsIgnoreCase(args[0])) {
                return definition;
            }
        }
        return null;
    }

    /**
     * Bukkit and Velocity expose a flat argument array. Resolve the literal path and
     * consume the required arguments before treating the dynamic command as handled.
     */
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

    static List<String> complete(
            List<DynamicCommandDefinition> definitions,
            String[] args,
            Predicate<String> hasPermission) {
        if (definitions == null || definitions.isEmpty()) {
            return Collections.emptyList();
        }
        if (args == null || args.length == 0) {
            List<String> result = new ArrayList<>();
            for (DynamicCommandDefinition definition : definitions) {
                if (visible(definition, hasPermission)) {
                    result.add(definition.getName());
                }
            }
            return result;
        }
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> result = new ArrayList<>();
            for (DynamicCommandDefinition definition : definitions) {
                if (visible(definition, hasPermission)
                        && definition.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    result.add(definition.getName());
                }
            }
            return result;
        }

        DynamicCommandDefinition definition = find(definitions, args);
        if (definition == null || !visible(definition, hasPermission)) {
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

    static List<String> merge(List<String> base, List<String> extra) {
        if (extra == null || extra.isEmpty()) {
            return base;
        }
        LinkedHashSet<String> merged = new LinkedHashSet<>(base);
        merged.addAll(extra);
        return new ArrayList<>(merged);
    }

    private static boolean visible(DynamicCommandDefinition definition, Predicate<String> hasPermission) {
        if (!definition.isListed()) {
            return false;
        }
        return !definition.isRequiresPermission()
                || hasPermission.test("queqiao." + definition.getName());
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

package com.github.theword.queqiao.command;

import io.github.theword.queqiao.core.command.ArgumentSpec;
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
        if (definition == null) {
            return Collections.emptyList();
        }

        DynamicCommandNode node = definition.getRoot();
        int consumedArguments = 0;
        for (int i = 1; i < args.length - 1; i++) {
            String token = args[i];
            if (!node.getChildren().isEmpty()) {
                DynamicCommandNode child = findChild(node, token);
                if (child == null) {
                    return Collections.emptyList();
                }
                node = child;
            } else if (!node.getArguments().isEmpty()) {
                if (consumedArguments >= node.getArguments().size()) {
                    return Collections.emptyList();
                }
                consumedArguments++;
            } else {
                return Collections.emptyList();
            }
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

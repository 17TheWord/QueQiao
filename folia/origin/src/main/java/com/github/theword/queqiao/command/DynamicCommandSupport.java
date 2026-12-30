package com.github.theword.queqiao.command;

import io.github.theword.queqiao.core.command.dynamic.DynamicCommandArguments;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;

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
        return DynamicCommandArguments.isValidInvocation(definition, args);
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

        return DynamicCommandArguments.completeArguments(definition, args);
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
}

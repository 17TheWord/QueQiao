package com.github.theword.queqiao.command

import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandArguments
import java.util.Locale

/**
 * 动态命令匹配与补全辅助（Paper）
 */
object DynamicCommandSupport {

    fun find(definitions: List<DynamicCommandDefinition>, args: Array<String>): DynamicCommandDefinition? {
        if (args.isEmpty()) return null
        return definitions.firstOrNull { it.name.equals(args[0], ignoreCase = true) }
    }

    fun isValidInvocation(definition: DynamicCommandDefinition, args: Array<String>): Boolean =
        DynamicCommandArguments.isValidInvocation(definition, args)

    fun complete(
        definitions: List<DynamicCommandDefinition>,
        args: Array<String>,
        hasPermission: (String) -> Boolean
    ): List<String> {
        if (definitions.isEmpty()) return emptyList()

        if (args.isEmpty()) {
            return definitions.filter { visible(it, hasPermission) }.map { it.name }
        }

        if (args.size == 1) {
            val prefix = args[0].lowercase(Locale.ROOT)
            return definitions
                .filter { visible(it, hasPermission) }
                .map { it.name }
                .filter { it.lowercase(Locale.ROOT).startsWith(prefix) }
        }

        val definition = find(definitions, args) ?: return emptyList()
        if (!visible(definition, hasPermission)) return emptyList()
        return DynamicCommandArguments.completeArguments(definition, args)
    }

    fun merge(base: List<String>, extra: List<String>): List<String> {
        if (extra.isEmpty()) return base
        val merged = LinkedHashSet<String>(base)
        merged.addAll(extra)
        return merged.toList()
    }

    private fun visible(definition: DynamicCommandDefinition, hasPermission: (String) -> Boolean): Boolean {
        if (!definition.isListed) return false
        return !definition.isRequiresPermission || hasPermission("queqiao.${definition.name}")
    }
}

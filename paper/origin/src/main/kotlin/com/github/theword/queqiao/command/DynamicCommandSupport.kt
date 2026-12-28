package com.github.theword.queqiao.command

import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandNode
import java.util.Locale

/**
 * 动态命令匹配与补全辅助（Paper）
 */
object DynamicCommandSupport {

    fun find(definitions: List<DynamicCommandDefinition>, args: Array<String>): DynamicCommandDefinition? {
        if (args.isEmpty()) return null
        return definitions.firstOrNull { it.name.equals(args[0], ignoreCase = true) }
    }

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
        var node = definition.root
        var consumedArguments = 0
        for (i in 1 until args.size - 1) {
            val token = args[i]
            if (node.children.isNotEmpty()) {
                node = node.children.firstOrNull { it.name.equals(token, ignoreCase = true) }
                    ?: return emptyList()
            } else if (node.arguments.isNotEmpty()) {
                if (consumedArguments >= node.arguments.size) return emptyList()
                consumedArguments++
            } else {
                return emptyList()
            }
        }

        val prefix = args[args.size - 1].lowercase(Locale.ROOT)
        if (node.children.isNotEmpty()) {
            return node.children
                .map { it.name }
                .filter { it.lowercase(Locale.ROOT).startsWith(prefix) }
        }
        val arguments = node.arguments
        if (consumedArguments < arguments.size) {
            return arguments[consumedArguments].suggestions
                .filter { it.lowercase(Locale.ROOT).startsWith(prefix) }
        }
        return emptyList()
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

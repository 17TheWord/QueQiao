package com.github.theword.queqiao.command

import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition
import io.github.theword.queqiao.core.command.ArgumentType
import java.util.Locale

/**
 * 动态命令匹配与补全辅助（Paper）
 */
object DynamicCommandSupport {

    fun find(definitions: List<DynamicCommandDefinition>, args: Array<String>): DynamicCommandDefinition? {
        if (args.isEmpty()) return null
        return definitions.firstOrNull { it.name.equals(args[0], ignoreCase = true) }
    }

    fun isValidInvocation(definition: DynamicCommandDefinition, args: Array<String>): Boolean {
        var node = definition.root
        var index = 1
        while (node.children.isNotEmpty()) {
            val token = args.getOrNull(index++) ?: return false
            node = node.children.firstOrNull { it.name.equals(token, ignoreCase = true) } ?: return false
        }
        for (argument in node.arguments) {
            index = consume(argument.type, args, index, args.size) ?: return false
        }
        return index == args.size
    }

    // Bukkit 已按空格拆词。带引号的 STRING 可能跨多个数组元素。
    private fun consume(type: ArgumentType, args: Array<String>, index: Int, limit: Int): Int? {
        if (index >= limit || args[index].isEmpty()) return null
        if (type == ArgumentType.GREEDY_STRING) return limit
        val quote = args[index].first()
        if (type != ArgumentType.STRING || quote !in "\"'") {
            // Brigadier 对 WORD 和未加引号的 STRING 使用相同的字符集。
            return if (args[index].all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_-.+" }) index + 1 else null
        }
        for (i in index until limit) {
            var escaped = false
            val part = args[i]
            for (j in (if (i == index) 1 else 0) until part.length) {
                val c = part[j]
                if (escaped) {
                    if (c != quote && c != '\\') return null
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == quote) {
                    return if (j == part.lastIndex) i + 1 else null
                }
            }
            if (escaped) return null
        }
        return null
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
        if (!visible(definition, hasPermission)) return emptyList()
        var node = definition.root
        var consumedArguments = 0
        var index = 1
        while (index < args.lastIndex) {
            val token = args[index]
            if (node.children.isNotEmpty()) {
                node = node.children.firstOrNull { it.name.equals(token, ignoreCase = true) }
                    ?: return emptyList()
                index++
            } else if (node.arguments.isNotEmpty()) {
                if (consumedArguments >= node.arguments.size) return emptyList()
                val type = node.arguments[consumedArguments++].type
                index = consume(type, args, index, args.lastIndex) ?: return emptyList()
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

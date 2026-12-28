package com.github.theword.queqiao.command

import com.github.theword.queqiao.utils.PaperTool.Companion.getPaperPlayer
import io.github.theword.queqiao.core.command.CommandExecutionContext
import io.github.theword.queqiao.core.event.model.PlayerModel
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

/**
 * 一次命令调用的执行上下文（Bukkit 版）。
 */
class PaperCommandContext(nativeSource: CommandSender) :
    CommandExecutionContext<CommandSender>(nativeSource) {

    override fun reply(message: String) {
        nativeSource.sendMessage(message)
    }

    override fun hasPermission(permission: String): Boolean {
        return nativeSource.hasPermission(permission)
    }

    override fun getPlayerModel(): PlayerModel? {
        val sender = nativeSource
        return if (sender is Player) getPaperPlayer(sender) else null
    }
}

package com.github.theword.queqiao.command;

import com.github.theword.queqiao.utils.SpigotTool;
import io.github.theword.queqiao.core.command.CommandExecutionContext;
import io.github.theword.queqiao.core.event.model.PlayerModel;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * 一次命令调用的执行上下文（Bukkit 版）。
 */
public final class SpigotCommandContext extends CommandExecutionContext<CommandSender> {

    public SpigotCommandContext(CommandSender nativeSource) {
        super(nativeSource);
    }

    @Override
    public void reply(String message) {
        nativeSource.sendMessage(message);
    }

    @Override
    public boolean hasPermission(String permission) {
        return nativeSource.hasPermission(permission);
    }

    @Override
    public PlayerModel getPlayerModel() {
        if (nativeSource instanceof Player) {
            return SpigotTool.getSpigotPlayer((Player) nativeSource);
        }
        return null;
    }
}

package com.github.theword.queqiao.command;

import io.github.theword.queqiao.core.command.CommandExecutionContext;
import io.github.theword.queqiao.core.event.model.PlayerModel;
import com.github.theword.queqiao.utils.VelocityTool;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.command.CommandSource;
import net.kyori.adventure.text.Component;

/**
 * 一次命令调用的执行上下文（Velocity 版）。
 */
public final class VelocityCommandContext extends CommandExecutionContext<CommandSource> {

    public VelocityCommandContext(CommandSource nativeSource) {
        super(nativeSource);
    }

    @Override
    public void reply(String message) {
        nativeSource.sendMessage(Component.text(message));
    }

    @Override
    public PlayerModel getPlayerModel() {
        return nativeSource instanceof Player ? VelocityTool.getVelocityPlayer((Player) nativeSource) : null;
    }

    @Override
    public boolean hasPermission(String permission) {
        return nativeSource.hasPermission(permission);
    }
}

package com.github.theword.queqiao.command;

import com.github.theword.queqiao.utils.FabricTool;
import io.github.theword.queqiao.core.command.CommandExecutionContext;
import io.github.theword.queqiao.core.event.model.PlayerModel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * 一次命令调用的执行上下文（Brigadier 版）。
 */
public final class FabricCommandContext extends CommandExecutionContext<CommandSourceStack> {

    public FabricCommandContext(CommandSourceStack nativeSource) {
        super(nativeSource);
    }

    @Override
    public void reply(String message) {
        nativeSource.sendSystemMessage(Component.literal(message));
    }

    @Override
    public boolean hasPermission(String permission) {
        // MOD 端无权限节点，统一按权限等级 2（OP）判定
        return FabricTool.permissionCheck(nativeSource);
    }

    @Override
    public PlayerModel getPlayerModel() {
        if (nativeSource.getEntity() instanceof ServerPlayer player) {
            return FabricTool.getFabricPlayer(player);
        }
        return null;
    }
}

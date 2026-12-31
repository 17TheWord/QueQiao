package com.github.theword.queqiao.command;

import com.github.theword.queqiao.PlatformContext;
import com.github.theword.queqiao.QueQiao;
import io.github.theword.queqiao.core.command.CommandRouter;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.constant.BaseConstant;
import io.github.theword.queqiao.core.constant.CommandConstant;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.List;

public class CommandExecutor extends CommandBase {

    private QueQiaoRuntime cachedRuntime;

    private CommandRouter<ICommandSender> cachedRouter;

    private List<DynamicCommandDefinition> cachedDefinitions;

    /**
     * Return the required permission level for this command.
     */
    @Override
    public int getRequiredPermissionLevel() {
        return CommandConstant.MOD_PERMISSION_LEVEL;
    }

    /**
     * Check if the given ICommandSender has permission to execute this command
     *
     * @param server 服务器
     * @param sender 发送者
     */
    @Override
    public boolean checkPermission(MinecraftServer server, ICommandSender sender) {
        return sender.canUseCommand(getRequiredPermissionLevel(), getName());
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, @Nullable BlockPos targetPos) {
        if (!checkPermission(server, sender)) return Collections.emptyList();
        QueQiaoRuntime runtime = QueQiao.getRuntime();
        if (runtime == null) return Collections.emptyList();

        List<DynamicCommandDefinition> definitions = dynamicCommands(runtime);
        ForgeCommandContext context = new ForgeCommandContext(sender);
        DynamicCommandDefinition dynamic = DynamicCommandSupport.find(definitions, args);
        if (dynamic != null && args.length > 1) {
            return DynamicCommandSupport.completeArguments(dynamic, context, args);
        }
        return router(runtime, definitions).tabComplete(context, args);
    }

    /**
     * Gets the name of the command
     */
    @Override
    public String getName() {
        return BaseConstant.COMMAND_HEADER;
    }

    /**
     * Gets the usage string for the command.
     *
     * @param sender 发送者
     */
    @Override
    public String getUsage(ICommandSender sender) {
        return "/" + BaseConstant.COMMAND_HEADER;
    }

    /**
     * Callback for when the command is executed
     *
     * @param server 服务器
     * @param sender 发送者
     * @param args   参数
     */
    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) {
        QueQiaoRuntime runtime = QueQiao.getRuntime();
        if (runtime == null) {
            sender.sendMessage(new TextComponentString(CommandConstant.RUNTIME_NOT_READY));
            return;
        }

        List<DynamicCommandDefinition> definitions = dynamicCommands(runtime);
        DynamicCommandDefinition dynamic = DynamicCommandSupport.find(definitions, args);
        if (dynamic != null) {
            if (!((PlatformContext) runtime.getPlatformContext()).isDynamicCommandActive(dynamic)) {
                new ForgeCommandContext(sender).reply("动态命令已失效。");
                return;
            }
            if (!canExecuteDynamic(sender, dynamic)) {
                sender.sendMessage(new TextComponentString("您没有权限执行此命令。"));
            } else if (!DynamicCommandSupport.isValidInvocation(dynamic, args)) {
                new ForgeCommandContext(sender).reply("动态命令参数错误。");
            }
            // 玩家命令已通过 Forge CommandEvent 转发，无需再次生成事件。
            return;
        }
        router(runtime, definitions).execute(new ForgeCommandContext(sender), args);
    }

    /**
     * 旧版 Forge 在根命令通过权限检查后先发布 CommandEvent，再执行子命令。
     */
    public static boolean canForwardDynamic(QueQiaoRuntime runtime, ICommandSender sender, String[] args) {
        DynamicCommandDefinition definition = DynamicCommandSupport.find(dynamicCommands(runtime), args);
        return definition == null || (((PlatformContext) runtime.getPlatformContext()).isDynamicCommandActive(definition)
                && canExecuteDynamic(sender, definition)
                && DynamicCommandSupport.isValidInvocation(definition, args));
    }

    private static boolean canExecuteDynamic(ICommandSender sender, DynamicCommandDefinition definition) {
        return !definition.isRequiresPermission()
                || new ForgeCommandContext(sender).hasPermission(definition.getName());
    }

    private static List<DynamicCommandDefinition> dynamicCommands(QueQiaoRuntime runtime) {
        return ((PlatformContext) runtime.getPlatformContext()).getDynamicCommands();
    }

    /**
     * 命令路由要求 Runtime 已启动，因此按当前 Runtime 实例惰性创建并缓存。
     */
    private synchronized CommandRouter<ICommandSender> router(
            QueQiaoRuntime runtime, List<DynamicCommandDefinition> definitions) {
        CommandRouter<ICommandSender> current = cachedRouter;
        if (current != null && cachedRuntime == runtime && cachedDefinitions == definitions) {
            return current;
        }

        CommandRouter<ICommandSender> created = runtime.createCommandRouter();
        DynamicCommandSupport.attach(created.getRootCommand(), definitions, runtime.getLogger());
        cachedRuntime = runtime;
        cachedDefinitions = definitions;
        cachedRouter = created;
        return created;
    }
}

package com.github.theword.queqiao.command;

import com.github.theword.queqiao.PlatformContext;
import io.github.theword.queqiao.core.command.CommandRouter;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.constant.CommandConstant;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;


public class CommandExecutor implements TabExecutor {

    private final Supplier<QueQiaoRuntime> runtimeSupplier;

    private QueQiaoRuntime cachedRuntime;

    private CommandRouter<CommandSender> cachedRouter;

    public CommandExecutor(Supplier<QueQiaoRuntime> runtimeSupplier) {
        this.runtimeSupplier = runtimeSupplier;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender commandSender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        QueQiaoRuntime runtime = runtimeSupplier.get();
        if (runtime == null) return false;

        List<DynamicCommandDefinition> dynamicCommands = dynamicCommands(runtime);
        DynamicCommandDefinition definition = DynamicCommandSupport.find(dynamicCommands, args);
        if (definition != null) {
            if (!((PlatformContext) runtime.getPlatformContext()).isDynamicCommandActive(definition)) {
                commandSender.sendMessage("动态命令已失效。");
                return false;
            }
            if (definition.isRequiresPermission()
                    && !commandSender.hasPermission("queqiao." + definition.getName())) {
                commandSender.sendMessage("您没有权限执行此命令。");
                return false;
            }
            if (!DynamicCommandSupport.isValidInvocation(definition, args)) {
                commandSender.sendMessage("命令参数或子命令不正确。");
                return false;
            }
            return true;
        }

        int result = router(runtime).execute(new SpigotCommandContext(commandSender), args);
        return result == CommandConstant.SUCCESS_SIGNAL;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender commandSender, @NotNull Command command,
                                      @NotNull String alias, @NotNull String[] args) {
        QueQiaoRuntime runtime = runtimeSupplier.get();
        if (runtime == null) return Collections.emptyList();

        List<String> completions = router(runtime).tabComplete(new SpigotCommandContext(commandSender), args);
        List<String> dynamic = DynamicCommandSupport.complete(
                dynamicCommands(runtime), args, commandSender::hasPermission);
        return DynamicCommandSupport.merge(completions, dynamic);
    }

    private static List<DynamicCommandDefinition> dynamicCommands(QueQiaoRuntime runtime) {
        if (!(runtime.getPlatformContext() instanceof PlatformContext)) {
            return Collections.emptyList();
        }
        return ((PlatformContext) runtime.getPlatformContext()).getDynamicCommands();
    }

    /**
     * 命令路由要求 Runtime 已启动，因此按当前 Runtime 实例惰性创建并缓存。
     */
    private CommandRouter<CommandSender> router(QueQiaoRuntime runtime) {
        CommandRouter<CommandSender> current = cachedRouter;
        if (current != null && cachedRuntime == runtime) {
            return current;
        }

        CommandRouter<CommandSender> created = runtime.createCommandRouter();
        cachedRuntime = runtime;
        cachedRouter = created;
        return created;
    }
}

package com.github.theword.queqiao.command;

import com.github.theword.queqiao.PlatformContext;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import io.github.theword.queqiao.core.command.CommandRouter;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
import net.kyori.adventure.text.Component;

import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

public class CommandExecutor implements SimpleCommand {

    private final Supplier<QueQiaoRuntime> runtimeSupplier;

    private QueQiaoRuntime cachedRuntime;

    private CommandRouter<CommandSource> cachedRouter;

    public CommandExecutor(Supplier<QueQiaoRuntime> runtimeSupplier) {
        this.runtimeSupplier = runtimeSupplier;
    }

    @Override
    public void execute(Invocation invocation) {
        QueQiaoRuntime runtime = runtimeSupplier.get();
        if (runtime == null) return;

        List<DynamicCommandDefinition> dynamicCommands = dynamicCommands(runtime);
        DynamicCommandDefinition definition = DynamicCommandSupport.find(dynamicCommands, invocation.arguments());
        if (definition != null) {
            if (!((PlatformContext) runtime.getPlatformContext()).isDynamicCommandActive(definition)) {
                invocation.source().sendMessage(Component.text("动态命令已失效。"));
                return;
            }
            if (definition.isRequiresPermission()
                    && !invocation.source().hasPermission("queqiao." + definition.getName())) {
                invocation.source().sendMessage(Component.text("您没有权限执行此命令。"));
            } else if (!DynamicCommandSupport.isValidInvocation(definition, invocation.arguments())) {
                invocation.source().sendMessage(Component.text("命令参数或子命令不正确。"));
            }
            return;
        }

        router(runtime).execute(new VelocityCommandContext(invocation.source()), invocation.arguments());
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        QueQiaoRuntime runtime = runtimeSupplier.get();
        if (runtime == null) return Collections.emptyList();

        List<String> completions = router(runtime).tabComplete(
                new VelocityCommandContext(invocation.source()), invocation.arguments());
        List<String> dynamic = DynamicCommandSupport.complete(
                dynamicCommands(runtime), invocation.arguments(), invocation.source()::hasPermission);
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
    private synchronized CommandRouter<CommandSource> router(QueQiaoRuntime runtime) {
        CommandRouter<CommandSource> current = cachedRouter;
        if (current != null && cachedRuntime == runtime) {
            return current;
        }

        CommandRouter<CommandSource> created = runtime.createCommandRouter();
        cachedRuntime = runtime;
        cachedRouter = created;
        return created;
    }
}

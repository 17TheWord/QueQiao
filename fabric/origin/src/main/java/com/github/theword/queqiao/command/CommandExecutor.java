package com.github.theword.queqiao.command;

import com.github.theword.queqiao.utils.FabricTool;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.github.theword.queqiao.core.command.ArgumentSpec;
import io.github.theword.queqiao.core.command.CommandNode;
import io.github.theword.queqiao.core.command.RootCommand;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.constant.BaseConstant;
import io.github.theword.queqiao.core.platform.PlatformResult;
import io.github.theword.queqiao.core.platform.PlatformResultCode;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
// IF > fabric-1.18.2
//import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
// ELSE
//import net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback;
// END IF
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.Locale;
import java.util.function.Supplier;

public class CommandExecutor {

    private static final Logger LOGGER = LoggerFactory.getLogger(BaseConstant.MODULE_NAME);

    private static volatile DynamicCommandBridge dynamicCommandBridge;

    public CommandExecutor(Supplier<QueQiaoRuntime> runtimeSupplier) {
        // 命令在服务端启动阶段注册，此时 Runtime 可能还不存在，因此使用延迟命令树
        RootCommand<ServerCommandSource> rootCommand =
                QueQiaoRuntime.createDeferredCommandTree(LOGGER, runtimeSupplier);

        // IF >= fabric-1.19
//        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
        // ELSE
//        CommandRegistrationCallback.EVENT.register((dispatcher, dedicated) -> {
        // END IF
            LiteralCommandNode<ServerCommandSource> registered = dispatcher.register(register(rootCommand));
            dynamicCommandBridge = new DynamicCommandBridge(registered, FabricTool::permissionCheck);
        });
    }

    /**
     * 把动态命令同步到 Brigadier 命令树
     *
     * @param server      服务端实例
     * @param definitions 当前全部动态命令定义
     * @return 同步结果
     */
    public static PlatformResult<Void> syncDynamicCommands(
            MinecraftServer server,
            List<DynamicCommandDefinition> definitions) {
        return syncDynamicCommands(server, definitions, () -> true, definition -> true);
    }

    public static PlatformResult<Void> syncDynamicCommands(
            MinecraftServer server,
            List<DynamicCommandDefinition> definitions,
            BooleanSupplier canCommit,
            Predicate<DynamicCommandDefinition> isActive) {
        DynamicCommandBridge bridge = dynamicCommandBridge;
        if (bridge == null) {
            return PlatformResult.failure(PlatformResultCode.FAILED, "命令表尚未初始化");
        }
        return bridge.syncDynamicCommands(server, definitions, canCommit, isActive);
    }

    /**
     * 递归将 Core 命令节点转换为 Brigadier 的 LiteralArgumentBuilder
     *
     * @param node 当前命令节点
     * @return Brigadier 命令构建器
     */
    private static LiteralArgumentBuilder<ServerCommandSource> register(CommandNode<ServerCommandSource> node) {
        LiteralArgumentBuilder<ServerCommandSource> builder = CommandManager.literal(node.getName());
        if (!node.isRoot() && node.requiresPermission()) {
            builder.requires(FabricTool::permissionCheck);
        }
        builder.executes(context ->
                node.execute(new FabricCommandContext(context.getSource()), Collections.emptyList()));
        for (CommandNode<ServerCommandSource> child : node.getChildren()) {
            builder.then(register(child));
        }
        List<ArgumentSpec> arguments = node.getArguments();
        if (!arguments.isEmpty()) {
            builder.then(registerArguments(node, arguments, 0));
        }
        return builder;
    }

    /**
     * 将 Core 参数声明映射为 Brigadier 参数节点链
     *
     * @param node      参数所属命令节点
     * @param arguments 参数声明列表
     * @param index     当前参数下标
     * @return Brigadier 参数构建器
     */
    private static RequiredArgumentBuilder<ServerCommandSource, String> registerArguments(
            CommandNode<ServerCommandSource> node, List<ArgumentSpec> arguments, int index) {
        ArgumentSpec spec = arguments.get(index);
        RequiredArgumentBuilder<ServerCommandSource, String> builder =
                CommandManager.argument(spec.getName(), argumentType(spec));
        if (!spec.getSuggestions().isEmpty()) {
            builder.suggests((context, suggestionsBuilder) -> {
                String remaining = suggestionsBuilder.getRemaining().toLowerCase(Locale.ROOT);
                for (String suggestion : spec.getSuggestions()) {
                    if (suggestion.toLowerCase(Locale.ROOT).startsWith(remaining)) {
                        suggestionsBuilder.suggest(suggestion);
                    }
                }
                return suggestionsBuilder.buildFuture();
            });
        }
        builder.executes(context -> {
            List<String> args = new ArrayList<>();
            for (ArgumentSpec argument : arguments) {
                try {
                    args.add(context.getArgument(argument.getName(), String.class));
                } catch (IllegalArgumentException e) {
                    break;
                }
            }
            return node.execute(new FabricCommandContext(context.getSource()), args);
        });
        if (index + 1 < arguments.size()) {
            builder.then(registerArguments(node, arguments, index + 1));
        }
        return builder;
    }

    private static StringArgumentType argumentType(ArgumentSpec spec) {
        switch (spec.getType()) {
            case WORD:
                return StringArgumentType.word();
            case STRING:
                return StringArgumentType.string();
            case GREEDY_STRING:
                return StringArgumentType.greedyString();
            default:
                throw new IllegalArgumentException("未知参数类型：" + spec.getType());
        }
    }
}

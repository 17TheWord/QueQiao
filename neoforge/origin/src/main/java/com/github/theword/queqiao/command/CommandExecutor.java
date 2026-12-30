package com.github.theword.queqiao.command;


import com.github.theword.queqiao.QueQiao;
import com.github.theword.queqiao.utils.NeoForgeTool;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.theword.queqiao.core.command.ArgumentSpec;
import io.github.theword.queqiao.core.command.CommandNode;
import io.github.theword.queqiao.core.command.RootCommand;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.constant.BaseConstant;
import io.github.theword.queqiao.core.platform.PlatformResult;
import io.github.theword.queqiao.core.platform.PlatformResultCode;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.server.command.ConfigCommand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.Locale;


@EventBusSubscriber(modid = BaseConstant.MOD_ID)
public class CommandExecutor {

    private static final Logger LOGGER = LoggerFactory.getLogger(BaseConstant.MODULE_NAME);

    private static volatile DynamicCommandBridge dynamicCommandBridge;

    @SubscribeEvent
    public static void onCommandRegister(RegisterCommandsEvent event) {
        // 命令注册发生在服务端启动阶段，此时 Runtime 可能还不存在，因此使用延迟命令树
        RootCommand<CommandSourceStack> rootCommand =
                QueQiaoRuntime.createDeferredCommandTree(LOGGER, QueQiao::getRuntime);

        LiteralCommandNode<CommandSourceStack> registered = event.getDispatcher().register(register(rootCommand));
        dynamicCommandBridge = new DynamicCommandBridge(registered, CommandExecutor::permissionCheck);
        ConfigCommand.register(event.getDispatcher());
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
    private static LiteralArgumentBuilder<CommandSourceStack> register(CommandNode<CommandSourceStack> node) {
        LiteralArgumentBuilder<CommandSourceStack> builder = Commands.literal(node.getName());
        if (!node.isRoot() && node.requiresPermission()) {
            builder.requires(commandSourceStack -> {
                try {
                    return NeoForgeTool.checkPermission(commandSourceStack.getPlayerOrException());
                } catch (CommandSyntaxException e) {
                    return false;
                }
            });
        }
        builder.executes(context ->
                node.execute(new NeoForgeCommandContext(context.getSource()), Collections.emptyList()));
        for (CommandNode<CommandSourceStack> child : node.getChildren()) {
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
    private static RequiredArgumentBuilder<CommandSourceStack, String> registerArguments(
            CommandNode<CommandSourceStack> node, List<ArgumentSpec> arguments, int index) {
        ArgumentSpec spec = arguments.get(index);
        RequiredArgumentBuilder<CommandSourceStack, String> builder =
                Commands.argument(spec.getName(), argumentType(spec));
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
            return node.execute(new NeoForgeCommandContext(context.getSource()), args);
        });
        if (index + 1 < arguments.size()) {
            builder.then(registerArguments(node, arguments, index + 1));
        }
        return builder;
    }

    private static boolean permissionCheck(CommandSourceStack source) {
        try {
            return NeoForgeTool.checkPermission(source.getPlayerOrException());
        } catch (CommandSyntaxException e) {
            return false;
        }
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

package com.github.theword.queqiao.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.github.theword.queqiao.core.command.ArgumentSpec;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandNode;
import io.github.theword.queqiao.core.platform.PlatformResult;
import io.github.theword.queqiao.core.platform.PlatformResultCode;
// IF > forge-1.16.5
//import net.minecraft.commands.CommandSourceStack;
//import net.minecraft.commands.Commands;
// ELSE
//import net.minecraft.command.CommandSource;
//import net.minecraft.command.Commands;
// END IF
import net.minecraft.server.MinecraftServer;
// IF > forge-1.16.5
//import net.minecraft.server.level.ServerPlayer;
// ELSE
//import net.minecraft.entity.player.ServerPlayerEntity;
// END IF

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;

/**
 * 动态命令与 Brigadier 命令树的桥接
 *
 * <p>把 core 的动态命令定义挂到已注册的 {@code /queqiao} 根节点下，并在每次全量同步时
 * 移除旧动态子节点、写入新节点，最后刷新在线玩家的命令树。
 */
public final class DynamicCommandBridge {

    // IF > forge-1.16.5
//    private final LiteralCommandNode<CommandSourceStack> rootNode;
    // ELSE
//    private final LiteralCommandNode<CommandSource> rootNode;
    // END IF
    // IF > forge-1.16.5
//    private final Predicate<CommandSourceStack> permissionCheck;
    // ELSE
//    private final Predicate<CommandSource> permissionCheck;
    // END IF
    private final Set<String> dynamicNames = new HashSet<>();
    // 正常同步与停服清理可能交错。清理开始时唤醒等待已失效快照的工作线程，
    // 不等待主线程真正执行队列中的旧任务。
    private final Map<CompletableFuture<Void>, BooleanSupplier> pendingCommits = new ConcurrentHashMap<>();

    public DynamicCommandBridge(
            // IF > forge-1.16.5
//            LiteralCommandNode<CommandSourceStack> rootNode,
            // ELSE
//            LiteralCommandNode<CommandSource> rootNode,
            // END IF
            // IF > forge-1.16.5
//            Predicate<CommandSourceStack> permissionCheck) {
            // ELSE
//            Predicate<CommandSource> permissionCheck) {
            // END IF
        this.rootNode = rootNode;
        this.permissionCheck = permissionCheck;
    }

    /**
     * 把动态命令快照同步到 Brigadier 命令树
     *
     * <p>可能由 WebSocket 线程调用；若不在服务端主线程，会投递到主线程并等待完成。
     *
     * @param server      服务端实例
     * @param definitions 当前全部动态命令定义
     * @return 同步结果
     */
    public PlatformResult<Void> syncDynamicCommands(
            MinecraftServer server,
            List<DynamicCommandDefinition> definitions) {
        return syncDynamicCommands(server, definitions, () -> true, definition -> true);
    }

    public PlatformResult<Void> syncDynamicCommands(
            MinecraftServer server,
            List<DynamicCommandDefinition> definitions,
            BooleanSupplier canCommit,
            Predicate<DynamicCommandDefinition> isActive) {
        if (definitions == null) {
            return PlatformResult.failure(PlatformResultCode.INVALID_ARGUMENT, "动态命令定义不能为 null");
        }
        cancelExpiredCommits();
        if (!canCommit.getAsBoolean()) {
            return PlatformResult.failure(PlatformResultCode.FAILED, "动态命令同步已失效");
        }
        try {
            if (server.isSameThread()) {
                applyIfCurrent(definitions, canCommit, isActive);
                refreshPlayers(server);
            } else {
                // 超时只能撤销尚未提交的快照；已开始提交时，以命令树的实际结果为准。
                CompletableFuture<Void> commit = new CompletableFuture<>();
                pendingCommits.put(commit, canCommit);
                try {
                    // 覆盖停服在前置检查与登记之间发生的窗口。
                    if (!canCommit.getAsBoolean()) {
                        return PlatformResult.failure(PlatformResultCode.FAILED, "动态命令同步已失效");
                    }
                    server.execute(() -> {
                        synchronized (commit) {
                            if (commit.isCancelled()) {
                                return;
                            }
                            try {
                                applyIfCurrent(definitions, canCommit, isActive);
                                commit.complete(null);
                            } catch (RuntimeException e) {
                                commit.completeExceptionally(e);
                                return;
                            }
                        }
                        refreshPlayers(server);
                    });
                    try {
                        commit.get(5, TimeUnit.SECONDS);
                    } catch (InterruptedException | TimeoutException e) {
                        synchronized (commit) {
                            if (commit.cancel(false)) {
                                throw e;
                            }
                        }
                        if (e instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                        }
                        commit.join();
                    }
                } finally {
                    pendingCommits.remove(commit);
                }
            }
            return PlatformResult.success(null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PlatformResult.failure(PlatformResultCode.FAILED, "同步动态命令被中断");
        } catch (Exception e) {
            Throwable cause = e;
            if (e instanceof ExecutionException && e.getCause() != null) {
                cause = e.getCause();
            }
            String message = cause.getMessage();
            if (message == null || message.trim().isEmpty()) {
                message = cause.getClass().getSimpleName();
            }
            return PlatformResult.failure(PlatformResultCode.FAILED, "同步动态命令失败：" + message);
        }
    }

    private void cancelExpiredCommits() {
        pendingCommits.forEach((commit, canCommit) -> {
            if (!canCommit.getAsBoolean()) {
                synchronized (commit) {
                    if (!canCommit.getAsBoolean()) {
                        commit.cancel(false);
                    }
                }
            }
        });
    }

    private void refreshPlayers(MinecraftServer server) {
        // IF > forge-1.16.5
//        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
        // ELSE
//        for (ServerPlayerEntity player : server.getPlayerList().getPlayers()) {
        // END IF
            try {
                server.getCommands().sendCommands(player);
            } catch (RuntimeException ignored) {
                // Server command table has already been updated.
            }
        }
    }

    private void applyIfCurrent(List<DynamicCommandDefinition> definitions,
                                BooleanSupplier canCommit,
                                Predicate<DynamicCommandDefinition> isActive) {
        if (!canCommit.getAsBoolean()) {
            throw new IllegalStateException("动态命令同步已失效");
        }
        applyDefinitions(definitions, isActive);
    }

    void applyDefinitions(List<DynamicCommandDefinition> definitions) {
        applyDefinitions(definitions, definition -> true);
    }

    private void applyDefinitions(List<DynamicCommandDefinition> definitions,
                                  Predicate<DynamicCommandDefinition> isActive) {
        // 先校验整份快照，避免后面的定义冲突时破坏现有命令树。
        // IF > forge-1.16.5
//        Map<String, LiteralCommandNode<CommandSourceStack>> replacements = new LinkedHashMap<>();
        // ELSE
//        Map<String, LiteralCommandNode<CommandSource>> replacements = new LinkedHashMap<>();
        // END IF
        Set<String> hidden = new HashSet<>();
        for (DynamicCommandDefinition definition : definitions) {
            if (definition == null) {
                continue;
            }
            String name = definition.getName();
            if (replacements.containsKey(name) || (rootNode.getChild(name) != null && !dynamicNames.contains(name))) {
                throw new IllegalArgumentException("动态命令与现有子命令冲突：" + name);
            }

            // IF > forge-1.16.5
//            LiteralArgumentBuilder<CommandSourceStack> builder = Commands.literal(name);
            // ELSE
//            LiteralArgumentBuilder<CommandSource> builder = Commands.literal(name);
            // END IF
            if (definition.isRequiresPermission()) {
                builder.requires(permissionCheck);
            }
            appendContents(builder, definition.getRoot(), () -> isActive.test(definition));
            replacements.put(name, builder.build());
            if (!definition.isListed()) {
                hidden.add(name);
                hideDescendants(replacements.get(name));
            }
        }
        for (String name : dynamicNames) {
            removeChild(rootNode, name);
        }
        dynamicNames.clear();
        replacements.values().forEach(rootNode::addChild);
        // Brigadier 按 children 枚举补全和客户端命令树，解析则使用 literals / arguments。
        // 仅移出枚举视图，保留精确匹配、权限和参数解析。注销时仍清理 literals。
        if (!hidden.isEmpty()) {
            rootNode.getChildren().removeIf(node -> hidden.contains(node.getName()));
        }
        dynamicNames.addAll(replacements.keySet());
    }

    private static void hideDescendants(CommandNode<?> node) {
        for (CommandNode<?> child : node.getChildren()) {
            hideDescendants(child);
        }
        node.getChildren().clear();
    }

    private static void appendContents(
            // IF > forge-1.16.5
//            ArgumentBuilder<CommandSourceStack, ?> builder,
            // ELSE
//            ArgumentBuilder<CommandSource, ?> builder,
            // END IF
            DynamicCommandNode node, BooleanSupplier isActive) {
        for (DynamicCommandNode child : node.getChildren()) {
            builder.then(buildLiteral(child, isActive));
        }
        if (!node.getArguments().isEmpty()) {
            builder.then(buildArguments(node.getArguments(), 0, isActive));
        } else if (node.getChildren().isEmpty()) {
            builder.executes(context -> executeIfActive(isActive));
        }
    }

    // IF > forge-1.16.5
//    private static LiteralArgumentBuilder<CommandSourceStack> buildLiteral(DynamicCommandNode node, BooleanSupplier isActive) {
    // ELSE
//    private static LiteralArgumentBuilder<CommandSource> buildLiteral(DynamicCommandNode node, BooleanSupplier isActive) {
    // END IF
        // IF > forge-1.16.5
//        LiteralArgumentBuilder<CommandSourceStack> builder = Commands.literal(node.getName());
        // ELSE
//        LiteralArgumentBuilder<CommandSource> builder = Commands.literal(node.getName());
        // END IF
        appendContents(builder, node, isActive);
        return builder;
    }

    // IF > forge-1.16.5
//    private static RequiredArgumentBuilder<CommandSourceStack, String> buildArguments(
    // ELSE
//    private static RequiredArgumentBuilder<CommandSource, String> buildArguments(
    // END IF
            List<ArgumentSpec> arguments,
            int index, BooleanSupplier isActive) {
        ArgumentSpec spec = arguments.get(index);
        // IF > forge-1.16.5
//        RequiredArgumentBuilder<CommandSourceStack, String> builder =
        // ELSE
//        RequiredArgumentBuilder<CommandSource, String> builder =
        // END IF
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
        if (index + 1 < arguments.size()) {
            builder.then(buildArguments(arguments, index + 1, isActive));
        } else {
            builder.executes(context -> executeIfActive(isActive));
        }
        return builder;
    }

    private static int executeIfActive(BooleanSupplier isActive) throws CommandSyntaxException {
        // 不把有效性放进 requires：平台刷新玩家命令树时 Core 事务可能尚未提交。
        if (!isActive.getAsBoolean()) {
            throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().create();
        }
        return 1;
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

    @SuppressWarnings("unchecked")
    // IF > forge-1.16.5
//    private static void removeChild(CommandNode<CommandSourceStack> parent, String name) {
    // ELSE
//    private static void removeChild(CommandNode<CommandSource> parent, String name) {
    // END IF
        try {
            Field childrenField = CommandNode.class.getDeclaredField("children");
            childrenField.setAccessible(true);
            // IF > forge-1.16.5
//            ((Map<String, CommandNode<CommandSourceStack>>) childrenField.get(parent)).remove(name);
            // ELSE
//            ((Map<String, CommandNode<CommandSource>>) childrenField.get(parent)).remove(name);
            // END IF

            Field literalsField = CommandNode.class.getDeclaredField("literals");
            literalsField.setAccessible(true);
            // IF > forge-1.16.5
//            ((Map<String, LiteralCommandNode<CommandSourceStack>>) literalsField.get(parent)).remove(name);
            // ELSE
//            ((Map<String, LiteralCommandNode<CommandSource>>) literalsField.get(parent)).remove(name);
            // END IF
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("无法更新 Brigadier 命令树", e);
        }
    }
}

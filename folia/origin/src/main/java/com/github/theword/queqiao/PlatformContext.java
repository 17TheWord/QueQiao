package com.github.theword.queqiao;

import com.github.theword.queqiao.utils.FoliaTool;
import com.google.gson.JsonElement;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.constant.ProtocolConstants.Api;
import io.github.theword.queqiao.core.constant.ServerTypeConstant;
import io.github.theword.queqiao.core.event.model.PlayerModel;
import io.github.theword.queqiao.core.event.model.TranslateModel;
import io.github.theword.queqiao.core.event.model.WorldModel;
import io.github.theword.queqiao.core.platform.AbstractPlatformContext;
import io.github.theword.queqiao.core.platform.PlatformCapabilityProvider;
import io.github.theword.queqiao.core.platform.PlatformResult;
import io.github.theword.queqiao.core.platform.PlatformResultCode;
import io.github.theword.queqiao.core.platform.QueQiaoVersionProvider;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Folia 平台上下文：core 与 Folia 服务端之间的唯一接入点。
 */
public class PlatformContext extends AbstractPlatformContext<Server, Component, Player>
        implements PlatformCapabilityProvider, QueQiaoVersionProvider {

    // 仅声明平台原语。别名、get_status、RCON 和配置开关由 Core 解析。
    private static final Map<String, Support> API_SUPPORT;

    static {
        Map<String, Support> apis = new LinkedHashMap<>();
        apis.put(Api.BROADCAST, Support.SUPPORTED);
        apis.put(Api.SEND_PRIVATE_MSG, Support.SUPPORTED);
        apis.put(Api.SEND_TITLE, Support.SUPPORTED);
        apis.put(Api.SEND_ACTIONBAR, Support.SUPPORTED);
        apis.put(Api.SEND_COMMAND, Support.SUPPORTED);
        apis.put(Api.GET_PLAYER, Support.SUPPORTED);
        apis.put(Api.GET_PLAYER_LIST, Support.SUPPORTED);
        apis.put(Api.GET_WORLD, Support.SUPPORTED);
        apis.put(Api.GET_WORLD_LIST, Support.SUPPORTED);
        apis.put(Api.REGISTER_COMMAND, Support.SUPPORTED);
        apis.put(Api.UNREGISTER_COMMAND, Support.SUPPORTED);
        API_SUPPORT = Collections.unmodifiableMap(apis);
    }

    private final String queQiaoVersion = QueQiao.instance.getDescription().getVersion();

    @Override
    public Map<String, Support> platformApiSupport() {
        return API_SUPPORT;
    }

    @Override
    public String getQueQiaoVersion() {
        return queQiaoVersion;
    }

    private volatile QueQiaoRuntime runtime;

    private volatile List<DynamicCommandDefinition> dynamicCommands = Collections.emptyList();
    private volatile Predicate<DynamicCommandDefinition> dynamicCommandActive = definition -> true;

    public PlatformContext(Server server) {
        super(server);
    }

    public void bindRuntime(QueQiaoRuntime runtime) {
        this.runtime = runtime;
    }

    public QueQiaoRuntime getRuntime() {
        return runtime;
    }

    public List<DynamicCommandDefinition> getDynamicCommands() {
        List<DynamicCommandDefinition> current = dynamicCommands;
        Predicate<DynamicCommandDefinition> active = dynamicCommandActive;
        if (current.stream().allMatch(active)) {
            return current;
        }
        List<DynamicCommandDefinition> result = new ArrayList<>();
        for (DynamicCommandDefinition definition : current) {
            if (active.test(definition)) {
                result.add(definition);
            }
        }
        return Collections.unmodifiableList(result);
    }

    public boolean isDynamicCommandActive(DynamicCommandDefinition definition) {
        return dynamicCommands.contains(definition) && dynamicCommandActive.test(definition);
    }

    @Override
    public PlatformResult<Void> syncDynamicCommands(List<DynamicCommandDefinition> definitions) {
        return syncDynamicCommands(definitions, () -> true, definition -> true);
    }

    // Core 0.8.2：在同一提交边界检查同步是否过期并发布快照。
    public synchronized PlatformResult<Void> syncDynamicCommands(List<DynamicCommandDefinition> definitions,
                                                                 BooleanSupplier canCommit,
                                                                 Predicate<DynamicCommandDefinition> isActive) {
        if (!canCommit.getAsBoolean()) {
            return PlatformResult.failure(PlatformResultCode.FAILED, "动态命令同步已失效");
        }
        dynamicCommandActive = isActive;
        dynamicCommands = Collections.unmodifiableList(new ArrayList<>(definitions));
        return PlatformResult.success(null);
    }

    @Override
    public String getServerType() {
        return ServerTypeConstant.SPIGOT;
    }

    @Override
    public String getServerVersion() {
        return server.getVersion();
    }

    @Override
    public Component jsonToComponent(JsonElement json) {
        return FoliaTool.buildComponent(json);
    }

    @Override
    public Collection<Player> getPlayers() {
        return new ArrayList<>(server.getOnlinePlayers());
    }

    @Override
    public String getPlayerName(Player player) {
        return player.getName();
    }

    @Override
    public UUID getPlayerUUID(Player player) {
        return player.getUniqueId();
    }

    @Override
    public PlayerModel getPlayerModel(Player player) {
        return onEntityThread(player, () -> FoliaTool.getFoliaPlayer(player));
    }

    @Override
    public PlatformResult<Void> broadcast(Component component) {
        Component message = withPrefix(component);
        server.getConsoleSender().sendMessage(message);
        return forEachPlayer(player -> player.sendMessage(message));
    }

    @Override
    public PlatformResult<Void> sendPrivateMessage(Player player, Component component) {
        return operationResult(() -> onEntityThread(player, () -> {
            player.sendMessage(withPrefix(component));
            return null;
        }));
    }

    @Override
    public PlatformResult<Void> sendTitleComponent(Component title, Component subtitle,
                                                   int fadeIn, int stay, int fadeOut) {
        Title.Times times = Title.Times.times(
                Duration.ofMillis(fadeIn * 50L),
                Duration.ofMillis(stay * 50L),
                Duration.ofMillis(fadeOut * 50L)
        );
        Title value = Title.title(
                title == null ? Component.empty() : title,
                subtitle == null ? Component.empty() : subtitle,
                times
        );
        return forEachPlayer(player -> player.showTitle(value));
    }

    @Override
    public PlatformResult<Void> sendActionBarComponent(Component component) {
        return forEachPlayer(player -> player.sendActionBar(component));
    }

    @Override
    public PlatformResult<Void> executeConsoleCommand(String command) {
        PlatformResult<Boolean> result = operationResult(
                () -> onGlobalThread(() -> server.dispatchCommand(server.getConsoleSender(), command)));
        if (!result.isSuccess() || !Boolean.TRUE.equals(result.getData())) {
            return PlatformResult.failure(PlatformResultCode.FAILED, "命令执行失败");
        }
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<List<WorldModel>> getWorlds() {
        return operationResult(() -> {
            // World time, weather and difficulty are global-region state.
            List<WorldModel> worlds = onGlobalThread(() -> {
                List<WorldModel> snapshot = new ArrayList<>();
                for (World world : server.getWorlds()) {
                    snapshot.add(new WorldModel(
                            world.getName(), dimensionOf(world), world.getFullTime(), world.getTime(),
                            world.hasStorm(), world.isThundering(), world.getDifficulty().name(), null));
                }
                return snapshot;
            });
            // Player locations belong to their individual entity regions. Only a non-tick thread
            // may wait for all of them without blocking one region on another.
            if (!Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread()) {
                countPlayers(worlds, getPlayers());
            }
            return worlds;
        });
    }

    private static void countPlayers(List<WorldModel> worlds, Collection<Player> players) {
        // 先向所有实体提交，再共享一次等待预算。下线的玩家不计入快照。
        List<CompletableFuture<String>> samples = new ArrayList<>();
        for (Player player : players) {
            CompletableFuture<String> sample = new CompletableFuture<>();
            samples.add(sample);
            if (!player.getScheduler().execute(QueQiao.instance, () -> {
                try {
                    sample.complete(player.isOnline() ? player.getWorld().getName() : null);
                } catch (RuntimeException e) {
                    sample.completeExceptionally(e);
                }
            }, () -> sample.complete(null), 1L)) {
                sample.complete(null);
            }
        }
        try {
            CompletableFuture.allOf(samples.toArray(new CompletableFuture<?>[0])).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("世界人数采集被中断", e);
        } catch (ExecutionException | TimeoutException e) {
            // 采集不完整时保留未知值，不返回错误的部分人数。
            return;
        }
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        for (CompletableFuture<String> sample : samples) {
            String name = sample.join();
            if (name != null) {
                counts.merge(name, 1, Integer::sum);
            }
        }
        for (WorldModel world : worlds) {
            world.setPlayerCount(counts.getOrDefault(world.getName(), 0));
        }
    }

    private static String dimensionOf(World world) {
        switch (world.getEnvironment()) {
            case NORMAL:
                return "minecraft:overworld";
            case NETHER:
                return "minecraft:the_nether";
            case THE_END:
                return "minecraft:the_end";
            default:
                return null;
        }
    }

    private PlatformResult<Void> forEachPlayer(Consumer<Player> operation) {
        return operationResult(() -> {
            for (Player player : getPlayers()) {
                onEntityThread(player, () -> {
                    operation.accept(player);
                    return null;
                });
            }
            return null;
        });
    }

    private static <T> T onGlobalThread(Supplier<T> operation) {
        if (Bukkit.isGlobalTickThread()) {
            return operation.get();
        }
        rejectCrossRegionWait();

        FutureTask<T> task = new FutureTask<>(operation::get);
        Bukkit.getGlobalRegionScheduler().execute(QueQiao.instance, task);
        return await(task);
    }

    private static <T> T onEntityThread(Player player, Supplier<T> operation) {
        if (Bukkit.isOwnedByCurrentRegion(player)) {
            return operation.get();
        }
        rejectCrossRegionWait();

        FutureTask<T> task = new FutureTask<>(operation::get);
        if (!player.getScheduler().execute(QueQiao.instance, task, () -> task.cancel(false), 1L)) {
            task.cancel(false);
        }
        return await(task);
    }

    private static void rejectCrossRegionWait() {
        if (Bukkit.isPrimaryThread() || Bukkit.isGlobalTickThread()) {
            throw new IllegalStateException("不能阻塞区域线程以等待另一个区域");
        }
    }

    private static <T> T await(FutureTask<T> task) {
        try {
            return task.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            task.cancel(false);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("平台操作被中断", e);
        } catch (ExecutionException | TimeoutException e) {
            task.cancel(false);
            throw new IllegalStateException("平台操作失败或超时", e);
        }
    }

    private static <T> PlatformResult<T> operationResult(Supplier<T> operation) {
        try {
            return PlatformResult.success(operation.get());
        } catch (RuntimeException e) {
            return PlatformResult.failure(PlatformResultCode.FAILED, "平台操作失败或超时");
        }
    }

    /**
     * 把 Adventure 的翻译组件拆成 TranslateModel。
     */
    @Override
    public TranslateModel parseTranslateModel(Component component) {
        if (!(component instanceof TranslatableComponent)) {
            return new TranslateModel(null, null, FoliaTool.getComponentText(component));
        }

        TranslatableComponent translatable = (TranslatableComponent) component;
        List<Component> args = translatable.args();

        TranslateModel[] childModels = new TranslateModel[args.size()];
        String[] formattedArgs = new String[args.size()];
        for (int i = 0; i < args.size(); i++) {
            TranslateModel child = parseTranslateModel(args.get(i));
            childModels[i] = child;
            formattedArgs[i] = child.getText();
        }

        String finalText = getTranslationService().translate(translatable.key(), formattedArgs);
        if (finalText == null || finalText.equals(translatable.key())) {
            finalText = FoliaTool.getComponentText(component);
        } else if (!component.children().isEmpty()) {
            StringBuilder builder = new StringBuilder(finalText);
            for (Component child : component.children()) {
                builder.append(parseTranslateModel(child).getText());
            }
            finalText = builder.toString();
        }

        return new TranslateModel(translatable.key(), childModels, finalText);
    }

    private Component withPrefix(Component component) {
        QueQiaoRuntime current = runtime;
        JsonElement prefix = current == null ? null : current.getMessagePrefixJsonElement();
        if (prefix == null) {
            return component;
        }
        return FoliaTool.buildComponent(prefix).append(component);
    }
}

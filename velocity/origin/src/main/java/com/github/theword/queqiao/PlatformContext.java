package com.github.theword.queqiao;

import com.github.theword.queqiao.utils.VelocityTool;
import com.google.gson.JsonElement;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import io.github.theword.queqiao.core.constant.ServerTypeConstant;
import io.github.theword.queqiao.core.event.model.PlayerModel;
import io.github.theword.queqiao.core.platform.AbstractPlatformContext;
import io.github.theword.queqiao.core.constant.ProtocolConstants.Api;
import io.github.theword.queqiao.core.platform.PlatformCapabilityProvider;
import io.github.theword.queqiao.core.platform.QueQiaoVersionProvider;
import java.util.Map;
import io.github.theword.queqiao.core.platform.PlatformResult;
import io.github.theword.queqiao.core.platform.PlatformResultCode;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.title.Title;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Velocity 平台上下文：core 与 Velocity 代理之间的唯一接入点。
 */
public class PlatformContext extends AbstractPlatformContext<ProxyServer, Component, Player>
        implements PlatformCapabilityProvider, QueQiaoVersionProvider {

    private static final Map<String, Support> API_SUPPORT = Map.ofEntries(
            Map.entry(Api.BROADCAST, Support.SUPPORTED),
            Map.entry(Api.SEND_TITLE, Support.SUPPORTED),
            Map.entry(Api.SEND_ACTIONBAR, Support.SUPPORTED),
            Map.entry(Api.SEND_PRIVATE_MSG, Support.SUPPORTED),
            Map.entry(Api.SEND_COMMAND, Support.SUPPORTED),
            Map.entry(Api.GET_PLAYER, Support.SUPPORTED),
            Map.entry(Api.GET_PLAYER_LIST, Support.SUPPORTED),
            Map.entry(Api.GET_WORLD_LIST, Support.UNSUPPORTED),
            Map.entry(Api.GET_WORLD, Support.UNSUPPORTED),
            Map.entry(Api.REGISTER_COMMAND, Support.SUPPORTED),
            Map.entry(Api.UNREGISTER_COMMAND, Support.SUPPORTED));

    // Read the installed plugin/mod version once when the context is created.
    private final String queQiaoVersion = BuildConstants.VERSION;

    @Override
    public Map<String, Support> platformApiSupport() {
        return API_SUPPORT;
    }

    @Override
    public String getQueQiaoVersion() {
        return queQiaoVersion;
    }

    /**
     * 由 {@link QueQiao} 在 Runtime 创建后回填，用于读取消息前缀。
     */
    private volatile QueQiaoRuntime runtime;

    private volatile List<DynamicCommandDefinition> dynamicCommands = Collections.emptyList();
    private volatile Predicate<DynamicCommandDefinition> dynamicCommandActive = definition -> true;

    public PlatformContext(ProxyServer server) {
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
        dynamicCommands = definitions == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(definitions));
        return PlatformResult.success(null);
    }

    @Override
    public String getServerType() {
        return ServerTypeConstant.VELOCITY;
    }

    @Override
    public String getServerVersion() {
        return server.getVersion().getVersion();
    }

    @Override
    public Component jsonToComponent(JsonElement json) {
        return GsonComponentSerializer.gson().deserializeFromTree(json);
    }

    @Override
    public Collection<Player> getPlayers() {
        return server.getAllPlayers();
    }

    @Override
    public String getPlayerName(Player player) {
        return player.getUsername();
    }

    @Override
    public UUID getPlayerUUID(Player player) {
        return player.getUniqueId();
    }

    @Override
    public PlayerModel getPlayerModel(Player player) {
        return VelocityTool.getVelocityPlayer(player);
    }

    @Override
    public PlatformResult<Void> broadcast(Component component) {
        server.sendMessage(withPrefix(component));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendPrivateMessage(Player player, Component component) {
        player.sendMessage(withPrefix(component));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendTitleComponent(Component title, Component subtitle,
                                                   int fadeIn, int stay, int fadeOut) {
        Title.Times times = Title.Times.times(
                Duration.ofMillis(fadeIn),
                Duration.ofMillis(stay),
                Duration.ofMillis(fadeOut)
        );
        server.showTitle(Title.title(
                title == null ? Component.empty() : title,
                subtitle == null ? Component.empty() : subtitle,
                times
        ));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendActionBarComponent(Component component) {
        server.sendActionBar(component);
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> executeConsoleCommand(String command) {
        try {
            Boolean ok = server.getCommandManager()
                    .executeAsync(server.getConsoleCommandSource(), command)
                    .get(5, TimeUnit.SECONDS);
            if (Boolean.TRUE.equals(ok)) {
                return PlatformResult.success(null);
            }
            return PlatformResult.failure(PlatformResultCode.FAILED, "命令执行失败");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PlatformResult.failure(PlatformResultCode.FAILED, "执行控制台命令被中断");
        } catch (Exception e) {
            return PlatformResult.failure(PlatformResultCode.FAILED,
                    "执行控制台命令失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    /**
     * 按配置拼接消息前缀（core 不再代平台拼接）。
     */
    private Component withPrefix(Component component) {
        QueQiaoRuntime current = runtime;
        JsonElement prefix = current == null ? null : current.getMessagePrefixJsonElement();
        Component result = prefix == null ? Component.empty() : jsonToComponent(prefix);
        return result.append(component);
    }
}

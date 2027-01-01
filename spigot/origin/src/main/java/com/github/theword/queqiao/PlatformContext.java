package com.github.theword.queqiao;

import com.github.theword.queqiao.utils.SpigotTool;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import com.google.gson.JsonElement;
import io.github.theword.queqiao.core.constant.ServerTypeConstant;
import io.github.theword.queqiao.core.event.model.PlayerModel;
import io.github.theword.queqiao.core.event.model.WorldModel;
import io.github.theword.queqiao.core.platform.AbstractPlatformContext;
import io.github.theword.queqiao.core.constant.ProtocolConstants.Api;
import io.github.theword.queqiao.core.platform.PlatformCapabilityProvider;
import io.github.theword.queqiao.core.platform.QueQiaoVersionProvider;
import java.util.Map;
import io.github.theword.queqiao.core.platform.PlatformResult;
import io.github.theword.queqiao.core.platform.PlatformResultCode;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Spigot 平台上下文：core 与 Spigot 服务端之间的唯一接入点。
 *
 * <p>Spigot 没有结构化消息组件，{@code C} 取 Bungee 的 {@code BaseComponent[]}。
 */
public class PlatformContext extends AbstractPlatformContext<Server, BaseComponent[], Player>
        implements PlatformCapabilityProvider, QueQiaoVersionProvider {

    private static final Map<String, Support> API_SUPPORT = Map.ofEntries(
            Map.entry(Api.BROADCAST, Support.SUPPORTED),
            Map.entry(Api.SEND_TITLE, Support.SUPPORTED),
            Map.entry(Api.SEND_ACTIONBAR, Support.SUPPORTED),
            Map.entry(Api.SEND_PRIVATE_MSG, Support.SUPPORTED),
            Map.entry(Api.SEND_COMMAND, Support.SUPPORTED),
            Map.entry(Api.GET_PLAYER, Support.SUPPORTED),
            Map.entry(Api.GET_PLAYER_LIST, Support.SUPPORTED),
            Map.entry(Api.GET_WORLD_LIST, Support.SUPPORTED),
            Map.entry(Api.GET_WORLD, Support.SUPPORTED),
            Map.entry(Api.REGISTER_COMMAND, Support.SUPPORTED),
            Map.entry(Api.UNREGISTER_COMMAND, Support.SUPPORTED));

    // Read the installed plugin/mod version once when the context is created.
    private final String queQiaoVersion = QueQiao.instance == null ? null : QueQiao.instance.getDescription().getVersion();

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
        dynamicCommands = definitions == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(definitions));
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
    public BaseComponent[] jsonToComponent(JsonElement json) {
        return SpigotTool.buildComponent(json);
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
        return SpigotTool.getSpigotPlayer(player);
    }

    @Override
    public PlatformResult<Void> broadcast(BaseComponent[] component) {
        server.spigot().broadcast(withPrefix(component));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendPrivateMessage(Player player, BaseComponent[] component) {
        player.sendMessage(TextComponent.toLegacyText(withPrefix(component)));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendTitleComponent(BaseComponent[] title, BaseComponent[] subtitle,
                                                   int fadeIn, int stay, int fadeOut) {
        String titleText = title == null ? "" : TextComponent.toLegacyText(title);
        String subtitleText = subtitle == null ? "" : TextComponent.toLegacyText(subtitle);

        for (Player player : server.getOnlinePlayers()) {
            player.sendTitle(titleText, subtitleText, fadeIn, stay, fadeOut);
        }
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendActionBarComponent(BaseComponent[] component) {
        for (Player player : server.getOnlinePlayers()) {
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR, component);
        }
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> executeConsoleCommand(String command) {
        try {
            if (Bukkit.isPrimaryThread()) {
                boolean ok = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
                if (ok) {
                    return PlatformResult.success(null);
                }
                return PlatformResult.failure(PlatformResultCode.FAILED, "命令执行失败");
            }
            CompletableFuture<Boolean> future = new CompletableFuture<>();
            Bukkit.getScheduler().runTask(QueQiao.instance, () -> {
                try {
                    future.complete(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command));
                } catch (Throwable t) {
                    future.completeExceptionally(t);
                }
            });
            boolean ok = future.get(5, TimeUnit.SECONDS);
            if (ok) {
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

    @Override
    public PlatformResult<List<WorldModel>> getWorlds() {
        List<WorldModel> worlds = new ArrayList<>();
        for (World world : server.getWorlds()) {
            WorldModel model = new WorldModel();
            model.setName(world.getName());
            model.setDimension(dimensionOf(world));
            model.setTime(world.getFullTime());
            model.setDayTime(world.getTime());
            model.setRaining(world.hasStorm());
            model.setThundering(world.isThundering());
            model.setDifficulty(world.getDifficulty().name());
            model.setPlayerCount(world.getPlayers().size());
            worlds.add(model);
        }
        return PlatformResult.success(worlds);
    }

    /**
     * 把 Bukkit 世界环境映射为原版维度 key；自定义环境无法确定原版维度，返回 null。
     */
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

    /**
     * 按配置拼接消息前缀（core 不再代平台拼接）。
     */
    private BaseComponent withPrefix(BaseComponent[] component) {
        BaseComponent textComponent = new TextComponent();

        QueQiaoRuntime current = runtime;
        JsonElement prefix = current == null ? null : current.getMessagePrefixJsonElement();
        if (prefix != null) {
            BaseComponent[] prefixComponents = SpigotTool.buildComponent(prefix);
            if (prefixComponents.length > 0) {
                textComponent.addExtra(prefixComponents[0]);
            }
        }

        for (BaseComponent base : component) {
            textComponent.addExtra(base);
        }
        return textComponent;
    }
}

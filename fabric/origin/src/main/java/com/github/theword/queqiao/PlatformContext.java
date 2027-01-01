package com.github.theword.queqiao;

import com.github.theword.queqiao.utils.FabricTool;
import com.google.gson.JsonElement;
import com.github.theword.queqiao.command.CommandExecutor;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.constant.ServerTypeConstant;
import io.github.theword.queqiao.core.event.model.PlayerModel;
import io.github.theword.queqiao.core.event.model.ServerPerformance;
import io.github.theword.queqiao.core.event.model.TpsInformation;
import io.github.theword.queqiao.core.event.model.TranslateModel;
import io.github.theword.queqiao.core.event.model.WorldModel;
import io.github.theword.queqiao.core.platform.AbstractPlatformContext;
import io.github.theword.queqiao.core.constant.ProtocolConstants.Api;
import io.github.theword.queqiao.core.platform.PlatformCapabilityProvider;
import io.github.theword.queqiao.core.platform.QueQiaoVersionProvider;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;
import io.github.theword.queqiao.core.constant.BaseConstant;
import io.github.theword.queqiao.core.platform.PlatformResult;
import io.github.theword.queqiao.core.platform.PlatformResultCode;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Fabric 平台上下文：core 与 Fabric 服务端之间的唯一接入点。
 *
 * <p>线程契约：core 可能从 WebSocket 工作线程直接调用这里的方法，
 * 本实现只做"发包"这类线程安全的操作，因此不做主线程调度。
 */
public class PlatformContext extends AbstractPlatformContext<MinecraftServer, Component, ServerPlayer>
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
    private final String queQiaoVersion = FabricLoader.getInstance().getModContainer(BaseConstant.MOD_ID)
            .map(container -> container.getMetadata().getVersion().getFriendlyString()).orElse(null);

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

    public PlatformContext(MinecraftServer server) {
        super(server);
    }

    public void bindRuntime(QueQiaoRuntime runtime) {
        this.runtime = runtime;
    }

    public QueQiaoRuntime getRuntime() {
        return runtime;
    }

    @Override
    public String getServerType() {
        return ServerTypeConstant.FABRIC;
    }

    @Override
    public String getServerVersion() {
        return server.getServerVersion();
    }

    @Override
    public Component jsonToComponent(JsonElement json) {
        return FabricTool.buildComponent(json);
    }

    @Override
    public Collection<ServerPlayer> getPlayers() {
        return server.getPlayerList().getPlayers();
    }

    @Override
    public String getPlayerName(ServerPlayer player) {
        return player.getName().getString();
    }

    @Override
    public UUID getPlayerUUID(ServerPlayer player) {
        return player.getUUID();
    }

    @Override
    public PlayerModel getPlayerModel(ServerPlayer player) {
        return FabricTool.getFabricPlayer(player);
    }

    @Override
    public PlatformResult<Void> broadcast(Component component) {
        sendPacket(new ClientboundSystemChatPacket(withPrefix(component), false));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendPrivateMessage(ServerPlayer player, Component component) {
        player.sendSystemMessage(withPrefix(component), false);
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendTitleComponent(Component title, Component subtitle, int fadeIn, int stay, int fadeOut) {
        sendPacket(new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut));
        if (title != null) {
            sendPacket(new ClientboundSetTitleTextPacket(title));
        }
        if (subtitle != null) {
            sendPacket(new ClientboundSetSubtitleTextPacket(subtitle));
        }
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendActionBarComponent(Component component) {
        sendPacket(new ClientboundSetActionBarTextPacket(component));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> executeConsoleCommand(String command) {
        try {
            Runnable task = () -> server.getCommands()
                    .performPrefixedCommand(server.createCommandSourceStack(), command);
            if (server.isSameThread()) {
                task.run();
            } else {
                server.submit(task).get(5, TimeUnit.SECONDS);
            }
            return PlatformResult.success(null);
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
        for (ServerLevel level : server.getAllLevels()) {
            WorldModel model = new WorldModel();
            model.setName(level.dimension().identifier().toString());
            model.setDimension(level.dimension().identifier().toString());
            model.setTime(level.getLevelData().getGameTime());
            model.setRaining(level.isRaining());
            model.setThundering(level.isThundering());
            model.setDifficulty(level.getLevelData().getDifficulty().getSerializedName());
            model.setPlayerCount(level.getPlayers(player -> true).size());
            worlds.add(model);
        }
        return PlatformResult.success(worlds);
    }

    @Override
    public PlatformResult<Void> syncDynamicCommands(List<DynamicCommandDefinition> definitions) {
        return CommandExecutor.syncDynamicCommands(server, definitions);
    }

    // Core 0.8.2 带提交有效性检查的重载；保留与 0.8.1 的源码兼容。
    public PlatformResult<Void> syncDynamicCommands(List<DynamicCommandDefinition> definitions,
                                                     BooleanSupplier canCommit,
                                                     Predicate<DynamicCommandDefinition> isActive) {
        return CommandExecutor.syncDynamicCommands(server, definitions, canCommit, isActive);
    }

    @Override
    public PlatformResult<ServerPerformance> getServerPerformance() {
        long[] tickTimes = server.getTickTimesNanos();
        if (tickTimes == null || tickTimes.length == 0) {
            return PlatformResult.failure(PlatformResultCode.FAILED, "无法读取服务器 tick 时间");
        }
        long total = 0;
        int count = 0;
        for (long tickTime : tickTimes) {
            if (tickTime > 0) {
                total += tickTime;
                count++;
            }
        }
        if (count == 0) {
            return PlatformResult.failure(PlatformResultCode.FAILED, "暂无服务器 tick 时间样本");
        }
        double mspt = (double) total / count / 1_000_000.0;
        double tps = mspt <= 0.0 ? 20.0 : Math.min(20.0, 1000.0 / mspt);
        return PlatformResult.success(new ServerPerformance(new TpsInformation(tps, null, null), mspt));
    }

    /**
     * 把 MC 的翻译组件拆成 {@link TranslateModel}，翻译文本由平台翻译服务提供。
     */
    @Override
    public TranslateModel parseTranslateModel(Component component) {
        if (!(component.getContents() instanceof TranslatableContents translatableContents)) {
            return new TranslateModel(null, null, component.getString());
        }

        return buildTranslateModel(
                translatableContents.getKey(),
                translatableContents.getArgs(),
                arg -> arg instanceof Component child
                        ? parseTranslateModel(child)
                        : new TranslateModel(null, null, String.valueOf(arg)),
                component.getString()
        );
    }

    /**
     * 按配置拼接消息前缀（core 不再代平台拼接）。
     */
    private MutableComponent withPrefix(Component component) {
        QueQiaoRuntime current = runtime;
        JsonElement prefix = current == null ? null : current.getMessagePrefixJsonElement();
        MutableComponent result = prefix == null ? Component.empty() : FabricTool.buildComponent(prefix);
        return result.append(component);
    }

    private void sendPacket(Packet<?> packet) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            player.connection.send(packet);
        }
    }
}
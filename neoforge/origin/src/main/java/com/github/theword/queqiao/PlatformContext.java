package com.github.theword.queqiao;

import com.github.theword.queqiao.utils.NeoForgeTool;
import com.google.gson.JsonElement;
import com.github.theword.queqiao.command.CommandExecutor;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.constant.BaseConstant;
import io.github.theword.queqiao.core.constant.ProtocolConstants.Api;
import io.github.theword.queqiao.core.constant.ServerTypeConstant;
import io.github.theword.queqiao.core.event.model.PlayerModel;
import io.github.theword.queqiao.core.event.model.TranslateModel;
import io.github.theword.queqiao.core.event.model.ServerPerformance;
import io.github.theword.queqiao.core.event.model.TpsInformation;
import io.github.theword.queqiao.core.event.model.WorldModel;
import io.github.theword.queqiao.core.platform.AbstractPlatformContext;
import io.github.theword.queqiao.core.platform.PlatformCapabilityProvider;
import io.github.theword.queqiao.core.platform.PlatformResult;
import io.github.theword.queqiao.core.platform.PlatformResultCode;
import io.github.theword.queqiao.core.platform.QueQiaoVersionProvider;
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
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.fml.ModList;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.UUID;

/**
 * NeoForge 平台上下文：core 与 NeoForge 服务端之间的唯一接入点。
 *
 * <p>线程契约：core 可能从 WebSocket 工作线程直接调用这里的方法，
 * 本实现只做发包这类线程安全的操作。
 */
public class PlatformContext extends AbstractPlatformContext<MinecraftServer, Component, ServerPlayer>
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

    private final String queQiaoVersion = ModList.get().getModContainerById(BaseConstant.MOD_ID)
            .map(mod -> mod.getModInfo().getVersion().toString()).orElse(null);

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
        return ServerTypeConstant.NEOFORGE;
    }

    @Override
    public String getServerVersion() {
        return server.getServerVersion();
    }

    @Override
    public Component jsonToComponent(JsonElement json) {
        return NeoForgeTool.buildComponent(json);
    }

    @Override
    public Collection<ServerPlayer> getPlayers() {
        return new ArrayList<ServerPlayer>(server.getPlayerList().getPlayers());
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
        return NeoForgeTool.getNeoForgePlayer(player);
    }

    @Override
    public PlatformResult<Void> broadcast(Component component) {
        sendPacket(new ClientboundSystemChatPacket(withPrefix(component), false));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendPrivateMessage(ServerPlayer player, Component component) {
        player.sendSystemMessage(withPrefix(component));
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
        return onServerThread(() -> {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command);
            return PlatformResult.success(null);
        }, "执行控制台命令");
    }

    @Override
    public PlatformResult<List<WorldModel>> getWorlds() {
        return onServerThread(() -> {
            List<WorldModel> worlds = new ArrayList<>();
            for (ServerLevel world : server.getAllLevels()) {
                String dimension = world.dimension().location().toString();
                worlds.add(new WorldModel(dimension, dimension, world.getGameTime(), world.getDayTime(),
                        world.isRaining(), world.isThundering(), world.getDifficulty().name().toLowerCase(Locale.ROOT), world.players().size()));
            }
            return PlatformResult.success(worlds);
        }, "读取世界状态");
    }

    @Override
    public PlatformResult<ServerPerformance> getServerPerformance() {
        return onServerThread(() -> {
            long[] tickTimes = server.getTickTimesNanos();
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
            double tps = Math.min(20.0, 1000.0 / mspt);
            return PlatformResult.success(new ServerPerformance(new TpsInformation(tps, null, null), mspt));
        }, "读取服务器性能");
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

    private <T> PlatformResult<T> onServerThread(Supplier<PlatformResult<T>> operation, String description) {
        try {
            if (server.isSameThread()) {
                return operation.get();
            }
            FutureTask<PlatformResult<T>> pending = new FutureTask<>(operation::get);
            server.execute(pending);
            try {
                return pending.get(5, TimeUnit.SECONDS);
            } finally {
                pending.cancel(false);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PlatformResult.failure(PlatformResultCode.FAILED, description + "被中断");
        } catch (Exception e) {
            return PlatformResult.failure(PlatformResultCode.FAILED,
                    description + "失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    /**
     * 把 MC 的翻译组件拆成 {@link TranslateModel}，翻译文本由平台翻译服务提供。
     */
    @Override
    public TranslateModel parseTranslateModel(Component component) {
        if (!(component.getContents() instanceof TranslatableContents translatableTextContent)) {
            return new TranslateModel(null, null, component.getString());
        }

        return buildTranslateModel(
                translatableTextContent.getKey(),
                translatableTextContent.getArgs(),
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
        MutableComponent result = prefix == null ? Component.empty() : NeoForgeTool.buildComponent(prefix);
        return result.append(component);
    }

    private void sendPacket(Packet<?> packet) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            player.connection.send(packet);
        }
    }
}

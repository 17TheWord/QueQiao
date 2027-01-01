package com.github.theword.queqiao;

import com.github.theword.queqiao.utils.FabricTool;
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
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.packet.s2c.play.GameMessageS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
// IF > fabric-1.16.5
//import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
//import net.minecraft.network.packet.s2c.play.TitleFadeS2CPacket;
// END IF
// IF <= fabric-1.18.2
//import net.minecraft.network.MessageType;
// END IF
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
// IF < fabric-1.19
//import net.minecraft.text.TranslatableText;
// ELSE
//import net.minecraft.text.TranslatableTextContent;
// END IF

// IF >= fabric-1.20
//import net.minecraft.network.packet.Packet;
// ELSE IF >= fabric-1.18
//import net.minecraft.network.Packet;
// ELSE
//import net.minecraft.network.Packet;
// END IF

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
 * Fabric 平台上下文：core 与 Fabric 服务端之间的唯一接入点。
 */
public class PlatformContext extends AbstractPlatformContext<MinecraftServer, Text, ServerPlayerEntity>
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

    private final String queQiaoVersion = FabricLoader.getInstance().getModContainer(BaseConstant.MOD_ID)
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse(null);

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
        return server.getVersion();
    }

    @Override
    public Text jsonToComponent(JsonElement json) {
        return FabricTool.buildComponent(json);
    }

    @Override
    public Collection<ServerPlayerEntity> getPlayers() {
        return new ArrayList<ServerPlayerEntity>(server.getPlayerManager().getPlayerList());
    }

    @Override
    public String getPlayerName(ServerPlayerEntity player) {
        return player.getName().getString();
    }

    @Override
    public UUID getPlayerUUID(ServerPlayerEntity player) {
        return player.getUuid();
    }

    @Override
    public PlayerModel getPlayerModel(ServerPlayerEntity player) {
        return FabricTool.getFabricPlayer(player);
    }

    @Override
    public PlatformResult<Void> broadcast(Text component) {
        Text message = withPrefix(component);
        // IF >= fabric-1.19.2
//        sendPacket(new GameMessageS2CPacket(message, false));
        // ELSE
//        sendPacket(new GameMessageS2CPacket(message, MessageType.SYSTEM, UUID.randomUUID()));
        // END IF
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendPrivateMessage(ServerPlayerEntity player, Text component) {
        player.sendMessage(withPrefix(component), false);
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendTitleComponent(Text title, Text subtitle, int fadeIn, int stay, int fadeOut) {
        // IF fabric-1.16.5
//        if (title != null) {
//            sendPacket(new TitleS2CPacket(TitleS2CPacket.Action.TITLE, title, fadeIn, stay, fadeOut));
//        }
//        if (subtitle != null) {
//            sendPacket(new TitleS2CPacket(TitleS2CPacket.Action.SUBTITLE, subtitle, fadeIn, stay, fadeOut));
//        }
        // ELSE
//        sendPacket(new TitleFadeS2CPacket(fadeIn, stay, fadeOut));
//        if (title != null) {
//            sendPacket(new TitleS2CPacket(title));
//        }
//        if (subtitle != null) {
//            sendPacket(new SubtitleS2CPacket(subtitle));
//        }
        // END IF
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendActionBarComponent(Text component) {
        // IF >= fabric-1.19.2
//        sendPacket(new GameMessageS2CPacket(component, true));
        // ELSE
//        sendPacket(new GameMessageS2CPacket(component, MessageType.GAME_INFO, UUID.randomUUID()));
        // END IF
        return PlatformResult.success(null);
    }


    @Override
    public PlatformResult<Void> executeConsoleCommand(String command) {
        return onServerThread(() -> {
            // IF >= fabric-1.21.11
//            server.getCommandManager().parseAndExecute(server.getCommandSource(), command);
            // ELSE IF >= fabric-1.19.2
//            server.getCommandManager().executeWithPrefix(server.getCommandSource(), command);
            // ELSE
//            server.getCommandManager().execute(server.getCommandSource(), command);
            // END IF
            return PlatformResult.success(null);
        }, "执行控制台命令");
    }

    @Override
    public PlatformResult<List<WorldModel>> getWorlds() {
        return onServerThread(() -> {
            List<WorldModel> worlds = new ArrayList<>();
            for (ServerWorld world : server.getWorlds()) {
                String dimension = world.getRegistryKey().getValue().toString();
                worlds.add(new WorldModel(dimension, dimension, world.getTime(), world.getTimeOfDay(),
                        world.isRaining(), world.isThundering(), world.getDifficulty().name().toLowerCase(Locale.ROOT), world.getPlayers().size()));
            }
            return PlatformResult.success(worlds);
        }, "读取世界状态");
    }

    @Override
    public PlatformResult<ServerPerformance> getServerPerformance() {
        return onServerThread(() -> {
            // IF >= fabric-1.20.4
//            long[] tickTimes = server.getTickTimes();
            // ELSE
//            long[] tickTimes = server.lastTickLengths;
            // END IF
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
            if (server.isOnThread()) {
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
    public TranslateModel parseTranslateModel(Text component) {
        // IF < fabric-1.19
//        if (!(component instanceof TranslatableText)) {
//            return new TranslateModel(null, null, component.getString());
//        }
//        TranslatableText translatableTextContent = (TranslatableText) component;
        // ELSE
//        if (!(component.getContent() instanceof TranslatableTextContent translatableTextContent)) {
//            return new TranslateModel(null, null, component.getString());
//        }
        // END IF

        return buildTranslateModel(
                translatableTextContent.getKey(),
                translatableTextContent.getArgs(),
                arg -> arg instanceof Text
                        ? parseTranslateModel((Text) arg)
                        : new TranslateModel(null, null, String.valueOf(arg)),
                component.getString()
        );
    }

    /**
     * 按配置拼接消息前缀（core 不再代平台拼接）。
     */
    private Text withPrefix(Text component) {
        QueQiaoRuntime current = runtime;
        JsonElement prefix = current == null ? null : current.getMessagePrefixJsonElement();
        if (prefix == null) {
            return component;
        }
        return FabricTool.buildComponent(prefix).append(component);
    }

    private void sendPacket(Packet<?> packet) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            player.networkHandler.sendPacket(packet);
        }
    }
}

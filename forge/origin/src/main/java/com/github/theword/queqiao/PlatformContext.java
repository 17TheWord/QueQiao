package com.github.theword.queqiao;

import com.github.theword.queqiao.utils.ForgeTool;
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
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.ModList;

// IF > forge-1.16.5
//import net.minecraft.network.chat.Component;
//import net.minecraft.network.chat.MutableComponent;
//import net.minecraft.network.protocol.Packet;
//import net.minecraft.network.protocol.game.*;
//import net.minecraft.server.level.ServerPlayer;
//import net.minecraft.server.level.ServerLevel;
// ELSE
//import net.minecraft.entity.player.ServerPlayerEntity;
//import net.minecraft.world.server.ServerWorld;
//import net.minecraft.network.IPacket;
//import net.minecraft.network.play.server.SChatPacket;
//import net.minecraft.network.play.server.STitlePacket;
//import net.minecraft.util.text.ChatType;
//import net.minecraft.util.text.IFormattableTextComponent;
//import net.minecraft.util.text.ITextComponent;
// END IF

// IF forge-1.18.2
//import net.minecraft.network.chat.ChatType;
// END IF

// IF forge-1.16.5
//import net.minecraft.util.text.TranslationTextComponent;
// ELSE IF forge-1.18.2
//import net.minecraft.network.chat.TranslatableComponent;
// ELSE
//import net.minecraft.network.chat.contents.TranslatableContents;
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
 * Forge 平台上下文：core 与 Forge 服务端之间的唯一接入点。
 *
 * <p>线程契约：core 可能从 WebSocket 工作线程直接调用这里的方法，
 * 本实现只做发包这类线程安全的操作。
 *
 * <p>组件与玩家类型在不同 MC 版本下不同，因此对外使用 {@link Object}，
 * 内部按版本分支转型。
 */
public class PlatformContext extends AbstractPlatformContext<MinecraftServer, Object, Object>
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
        return ServerTypeConstant.FORGE;
    }

    @Override
    public String getServerVersion() {
        return server.getServerVersion();
    }

    @Override
    public Object jsonToComponent(JsonElement json) {
        return ForgeTool.buildComponent(json);
    }

    @Override
    public Collection<Object> getPlayers() {
        return new ArrayList<Object>(server.getPlayerList().getPlayers());
    }

    @Override
    public String getPlayerName(Object player) {
        // IF > forge-1.16.5
//        return ((ServerPlayer) player).getName().getString();
        // ELSE
//        return ((ServerPlayerEntity) player).getName().getString();
        // END IF
    }

    @Override
    public UUID getPlayerUUID(Object player) {
        // IF > forge-1.16.5
//        return ((ServerPlayer) player).getUUID();
        // ELSE
//        return ((ServerPlayerEntity) player).getUUID();
        // END IF
    }

    @Override
    public PlayerModel getPlayerModel(Object player) {
        // IF > forge-1.16.5
//        return ForgeTool.getForgePlayer((ServerPlayer) player);
        // ELSE
//        return ForgeTool.getForgePlayer((ServerPlayerEntity) player);
        // END IF
    }

    @Override
    public PlatformResult<Void> broadcast(Object component) {
        Object message = withPrefix(component);
        // IF >= forge-1.19
//        sendPacket(new ClientboundSystemChatPacket((Component) message, false));
        // ELSE IF >= forge-1.18
//        sendPacket(new ClientboundChatPacket((Component) message, ChatType.CHAT, UUID.randomUUID()));
        // ELSE
//        sendPacket(new SChatPacket((ITextComponent) message, ChatType.CHAT, UUID.randomUUID()));
        // END IF
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendPrivateMessage(Object player, Object component) {
        // IF >= forge-1.19
//        ((ServerPlayer) player).sendSystemMessage((Component) withPrefix(component));
        // ELSE IF >= forge-1.18
//        ((ServerPlayer) player).sendMessage((Component) withPrefix(component), UUID.randomUUID());
        // ELSE
//        ((ServerPlayerEntity) player).sendMessage((ITextComponent) withPrefix(component), UUID.randomUUID());
        // END IF
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendTitleComponent(Object title, Object subtitle, int fadeIn, int stay, int fadeOut) {
        // IF >= forge-1.18
//        sendPacket(new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut));
//        if (title != null) {
//            sendPacket(new ClientboundSetTitleTextPacket((Component) title));
//        }
//        if (subtitle != null) {
//            sendPacket(new ClientboundSetSubtitleTextPacket((Component) subtitle));
//        }
        // ELSE
//        sendPacket(new STitlePacket(fadeIn, stay, fadeOut));
//        if (title != null) {
//            sendPacket(new STitlePacket(STitlePacket.Type.TITLE, (ITextComponent) title));
//        }
//        if (subtitle != null) {
//            sendPacket(new STitlePacket(STitlePacket.Type.SUBTITLE, (ITextComponent) subtitle));
//        }
        // END IF
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendActionBarComponent(Object component) {
        // IF >= forge-1.18
//        sendPacket(new ClientboundSetActionBarTextPacket((Component) component));
        // ELSE
//        sendPacket(new SChatPacket((ITextComponent) component, ChatType.GAME_INFO, UUID.randomUUID()));
        // END IF
        return PlatformResult.success(null);
    }


    @Override
    public PlatformResult<Void> executeConsoleCommand(String command) {
        return onServerThread(() -> {
            // IF >= forge-1.19.2
//            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command);
            // ELSE
//            server.getCommands().performCommand(server.createCommandSourceStack(), command);
            // END IF
            return PlatformResult.success(null);
        }, "执行控制台命令");
    }

    @Override
    public PlatformResult<List<WorldModel>> getWorlds() {
        return onServerThread(() -> {
            List<WorldModel> worlds = new ArrayList<>();
            // IF > forge-1.16.5
//            for (ServerLevel world : server.getAllLevels()) {
            // ELSE
//            for (ServerWorld world : server.getAllLevels()) {
            // END IF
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
            // IF >= forge-1.21
//            long[] tickTimes = server.getTickTimesNanos();
            // ELSE
//            long[] tickTimes = server.tickTimes;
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
    public TranslateModel parseTranslateModel(Object component) {
        // IF forge-1.16.5
//        if (!(component instanceof TranslationTextComponent)) {
//            return new TranslateModel(null, null, componentText(component));
//        }
//        TranslationTextComponent translatableTextContent = (TranslationTextComponent) component;
        // ELSE IF forge-1.18.2
//        Component textComponent = (Component) component;
//        if (!(textComponent instanceof TranslatableComponent)) {
//            return new TranslateModel(null, null, componentText(textComponent));
//        }
//        TranslatableComponent translatableTextContent = (TranslatableComponent) textComponent;
        // ELSE
//        Component textComponent = (Component) component;
//        if (!(textComponent.getContents() instanceof TranslatableContents translatableTextContent)) {
//            return new TranslateModel(null, null, componentText(textComponent));
//        }
        // END IF

        return buildTranslateModel(
                translatableTextContent.getKey(),
                translatableTextContent.getArgs(),
                this::parseTranslateArgument,
                componentText(component)
        );
    }

    // IF forge-1.16.5
//    private TranslateModel parseTranslateArgument(Object arg) {
//        return arg instanceof ITextComponent
//                ? parseTranslateModel(arg)
//                : new TranslateModel(null, null, String.valueOf(arg));
//    }
//
//    private String componentText(Object component) {
//        return ((ITextComponent) component).getString();
//    }
    // ELSE
//    private TranslateModel parseTranslateArgument(Object arg) {
//        return arg instanceof Component
//                ? parseTranslateModel(arg)
//                : new TranslateModel(null, null, String.valueOf(arg));
//    }
//
//    private String componentText(Object component) {
//        return ((Component) component).getString();
//    }
    // END IF

    /**
     * 按配置拼接消息前缀（core 不再代平台拼接）。
     */
    // IF > forge-1.16.5
//    private Object withPrefix(Object component) {
//        QueQiaoRuntime current = runtime;
//        JsonElement prefix = current == null ? null : current.getMessagePrefixJsonElement();
//        if (prefix == null) {
//            return component;
//        }
//        MutableComponent result = ForgeTool.buildComponent(prefix);
//        return result == null ? component : result.append((Component) component);
//    }
    // ELSE
//    private Object withPrefix(Object component) {
//        QueQiaoRuntime current = runtime;
//        JsonElement prefix = current == null ? null : current.getMessagePrefixJsonElement();
//        if (prefix == null) {
//            return component;
//        }
//        IFormattableTextComponent result = ForgeTool.buildComponent(prefix);
//        return result == null ? component : result.append((ITextComponent) component);
//    }
    // END IF

    // IF > forge-1.16.5
//    private void sendPacket(Packet<?> packet) {
//        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
//            player.connection.send(packet);
//        }
//    }
    // ELSE
//    private void sendPacket(IPacket<?> packet) {
//        for (ServerPlayerEntity player : server.getPlayerList().getPlayers()) {
//            player.connection.send(packet);
//        }
//    }
    // END IF
}

package com.github.theword.queqiao;

import com.github.theword.queqiao.utils.ForgeTool;
import com.google.gson.JsonElement;
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition;
import io.github.theword.queqiao.core.constant.ProtocolConstants.Api;
import io.github.theword.queqiao.core.constant.ServerTypeConstant;
import io.github.theword.queqiao.core.event.model.PlayerModel;
import io.github.theword.queqiao.core.event.model.ServerPerformance;
import io.github.theword.queqiao.core.event.model.TpsInformation;
import io.github.theword.queqiao.core.event.model.WorldModel;
import io.github.theword.queqiao.core.event.model.TranslateModel;
import io.github.theword.queqiao.core.platform.AbstractPlatformContext;
import io.github.theword.queqiao.core.platform.PlatformCapabilityProvider;
import io.github.theword.queqiao.core.platform.PlatformResult;
import io.github.theword.queqiao.core.platform.PlatformResultCode;
import io.github.theword.queqiao.core.platform.QueQiaoVersionProvider;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S02PacketChat;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.IChatComponent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;
import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * GTNH 1.7.10 平台上下文：core 与 1.7.10 Forge 服务端之间的唯一接入点。
 *
 * <p>线程契约：core 可能从 WebSocket 工作线程直接调用这里的方法，
 * 命令执行与世界/性能查询由服务端线程完成。
 */
public class PlatformContext extends AbstractPlatformContext<MinecraftServer, IChatComponent, EntityPlayerMP>
        implements PlatformCapabilityProvider, QueQiaoVersionProvider {

    // 仅声明平台原语。别名、get_status、RCON 和配置开关由 Core 解析。
    private static final Map<String, Support> API_SUPPORT;

    static {
        Map<String, Support> apis = new LinkedHashMap<>();
        apis.put(Api.BROADCAST, Support.SUPPORTED);
        apis.put(Api.SEND_PRIVATE_MSG, Support.SUPPORTED);
        // 1.7.10 仅通过 S02PacketChat 降级，不能显示原生标题或动作栏。
        apis.put(Api.SEND_TITLE, Support.UNSUPPORTED);
        apis.put(Api.SEND_ACTIONBAR, Support.UNSUPPORTED);
        apis.put(Api.SEND_COMMAND, Support.SUPPORTED);
        apis.put(Api.GET_PLAYER, Support.SUPPORTED);
        apis.put(Api.GET_PLAYER_LIST, Support.SUPPORTED);
        apis.put(Api.GET_WORLD, Support.SUPPORTED);
        apis.put(Api.GET_WORLD_LIST, Support.SUPPORTED);
        apis.put(Api.REGISTER_COMMAND, Support.SUPPORTED);
        apis.put(Api.UNREGISTER_COMMAND, Support.SUPPORTED);
        API_SUPPORT = Collections.unmodifiableMap(apis);
    }

    @Override
    public Map<String, Support> platformApiSupport() {
        return API_SUPPORT;
    }

    @Override
    public String getQueQiaoVersion() {
        return Tags.VERSION;
    }

    /**
     * 由 {@link QueQiao} 在 Runtime 创建后回填，用于读取消息前缀。
     */
    private volatile QueQiaoRuntime runtime;

    private volatile List<DynamicCommandDefinition> dynamicCommands = Collections.emptyList();
    private volatile Predicate<DynamicCommandDefinition> dynamicCommandActive = definition -> true;

    // 1.7.10 的服务端 tick 负责消费来自其它线程的任务。
    private final Thread serverThread = Thread.currentThread();
    private final ConcurrentLinkedQueue<FutureTask<?>> serverTasks = new ConcurrentLinkedQueue<>();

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
        return server.getMinecraftVersion();
    }

    @Override
    public IChatComponent jsonToComponent(JsonElement json) {
        return ForgeTool.buildComponent(json);
    }

    @Override
    public Collection<EntityPlayerMP> getPlayers() {
        return new ArrayList<EntityPlayerMP>(server.getConfigurationManager().playerEntityList);
    }

    @Override
    public String getPlayerName(EntityPlayerMP player) {
        return player.getDisplayName();
    }

    @Override
    public UUID getPlayerUUID(EntityPlayerMP player) {
        return player.getUniqueID();
    }

    @Override
    public PlayerModel getPlayerModel(EntityPlayerMP player) {
        return ForgeTool.getForgePlayer(player);
    }

    @Override
    public PlatformResult<Void> broadcast(IChatComponent component) {
        sendPacket(new S02PacketChat(withPrefix(component), true));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendPrivateMessage(EntityPlayerMP player, IChatComponent component) {
        player.addChatComponentMessage(withPrefix(component));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendTitleComponent(IChatComponent title, IChatComponent subtitle, int fadeIn, int stay, int fadeOut) {
        if (title != null) {
            sendPacket(new S02PacketChat(title, false));
        }
        if (subtitle != null) {
            sendPacket(new S02PacketChat(subtitle, false));
        }
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> sendActionBarComponent(IChatComponent component) {
        sendPacket(new S02PacketChat(component, false));
        return PlatformResult.success(null);
    }

    @Override
    public PlatformResult<Void> executeConsoleCommand(String command) {
        return onServerThread(() -> {
            server.getCommandManager().executeCommand(server, command);
            return PlatformResult.success(null);
        });
    }

    @Override
    public PlatformResult<List<WorldModel>> getWorlds() {
        return onServerThread(() -> {
            List<WorldModel> worlds = new ArrayList<>();
            for (WorldServer world : DimensionManager.getWorlds()) {
                String name = ForgeTool.worldName(world.provider.dimensionId);
                worlds.add(new WorldModel(name, name, world.getTotalWorldTime(),
                        world.getWorldTime(), world.isRaining(), world.isThundering(),
                        world.difficultySetting.name(), world.playerEntities.size()));
            }
            return PlatformResult.success(worlds);
        });
    }

    @Override
    public PlatformResult<ServerPerformance> getServerPerformance() {
        return onServerThread(() -> {
            long total = 0;
            int count = 0;
            for (long tickTime : server.tickTimeArray) {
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
        });
    }

    /**
     * 旧版命令 API 只注册一次 /queqiao，子树由执行器读取不可变快照。
     */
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

    private <T> PlatformResult<T> onServerThread(Callable<PlatformResult<T>> action) {
        Future<PlatformResult<T>> task = null;
        try {
            if (Thread.currentThread() == serverThread) {
                return action.call();
            }
            FutureTask<PlatformResult<T>> scheduled = new FutureTask<>(action);
            task = scheduled;
            serverTasks.add(scheduled);
            return task.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PlatformResult.failure(PlatformResultCode.FAILED, "服务端操作被中断");
        } catch (Exception e) {
            return PlatformResult.failure(PlatformResultCode.FAILED,
                    "服务端操作失败：" + e.getClass().getSimpleName());
        } finally {
            if (task != null && !task.isDone()) {
                task.cancel(false);
            }
        }
    }

    public void drainServerTasks() {
        FutureTask<?> task;
        while ((task = serverTasks.poll()) != null) {
            task.run();
        }
    }

    /**
     * 把 MC 的翻译组件拆成 {@link TranslateModel}，翻译文本由平台翻译服务提供。
     */
    @Override
    public TranslateModel parseTranslateModel(IChatComponent component) {
        if (!(component instanceof ChatComponentTranslation)) {
            return new TranslateModel(null, null, component.getUnformattedText());
        }

        ChatComponentTranslation translation = (ChatComponentTranslation) component;
        return buildTranslateModel(
                translation.getKey(),
                translation.getFormatArgs(),
                arg -> arg instanceof IChatComponent
                        ? parseTranslateModel((IChatComponent) arg)
                        : new TranslateModel(null, null, String.valueOf(arg)),
                component.getUnformattedText()
        );
    }

    /**
     * 按配置拼接消息前缀（core 不再代平台拼接）。
     */
    private IChatComponent withPrefix(IChatComponent component) {
        QueQiaoRuntime current = runtime;
        JsonElement prefix = current == null ? null : current.getMessagePrefixJsonElement();
        if (prefix == null) {
            return component;
        }
        return ForgeTool.buildComponent(prefix).appendSibling(component);
    }

    private void sendPacket(Packet packet) {
        for (EntityPlayerMP player : getPlayers()) {
            player.playerNetServerHandler.sendPacket(packet);
        }
    }
}

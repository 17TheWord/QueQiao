package com.github.theword.queqiao

import com.github.theword.queqiao.utils.PaperTool.Companion.buildComponent
import com.github.theword.queqiao.utils.PaperTool.Companion.getComponentText
import com.github.theword.queqiao.utils.PaperTool.Companion.getPaperPlayer
import com.google.gson.JsonElement
import io.github.theword.queqiao.core.command.dynamic.DynamicCommandDefinition
import io.github.theword.queqiao.core.constant.ServerTypeConstant
import io.github.theword.queqiao.core.event.model.PlayerModel
import io.github.theword.queqiao.core.event.model.ServerPerformance
import io.github.theword.queqiao.core.event.model.TpsInformation
import io.github.theword.queqiao.core.event.model.TranslateModel
import io.github.theword.queqiao.core.event.model.WorldModel
import io.github.theword.queqiao.core.platform.AbstractPlatformContext
import io.github.theword.queqiao.core.constant.ProtocolConstants.Api
import io.github.theword.queqiao.core.platform.PlatformCapabilityProvider
import io.github.theword.queqiao.core.platform.PlatformCapabilityProvider.Support
import io.github.theword.queqiao.core.platform.QueQiaoVersionProvider
import io.github.theword.queqiao.core.platform.PlatformResult
import io.github.theword.queqiao.core.platform.PlatformResultCode
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TranslatableComponent
import net.kyori.adventure.title.Title
import net.kyori.adventure.util.Ticks
import org.bukkit.Bukkit
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.function.BooleanSupplier
import java.util.function.Predicate

/** 0.8.1/0.8.2 过渡期的提交重载，升级依赖后可移除该兼容接口。 */
interface DynamicCommandSyncCompatibility {
    fun syncDynamicCommands(
        definitions: List<DynamicCommandDefinition>,
        canCommit: BooleanSupplier,
        isActive: Predicate<DynamicCommandDefinition>
    ): PlatformResult<Void>
}

/**
 * Paper 平台上下文：core 与 Paper 服务端之间的唯一接入点。
 *
 * 线程契约：core 可能从 WebSocket 工作线程直接调用这里的方法，
 * 而 Bukkit 的部分 API 要求主线程；本实现只使用线程安全的发送接口。
 */
class PlatformContext(server: Server) :
    AbstractPlatformContext<Server, Component, Player>(server), DynamicCommandSyncCompatibility,
    PlatformCapabilityProvider, QueQiaoVersionProvider {

    private val apiSupport: Map<String, Support> = java.util.Collections.unmodifiableMap(mapOf(
        Api.BROADCAST to Support.SUPPORTED,
        Api.SEND_TITLE to Support.SUPPORTED,
        Api.SEND_ACTIONBAR to Support.SUPPORTED,
        Api.SEND_PRIVATE_MSG to Support.SUPPORTED,
        Api.SEND_COMMAND to Support.SUPPORTED,
        Api.GET_PLAYER to Support.SUPPORTED,
        Api.GET_PLAYER_LIST to Support.SUPPORTED,
        Api.GET_WORLD_LIST to Support.SUPPORTED,
        Api.GET_WORLD to Support.SUPPORTED,
        Api.REGISTER_COMMAND to Support.SUPPORTED,
        Api.UNREGISTER_COMMAND to Support.SUPPORTED
    ))
    private val installedQueQiaoVersion: String = QueQiao.instance.pluginMeta.version

    override fun platformApiSupport(): Map<String, Support> = apiSupport

    override fun getQueQiaoVersion(): String = installedQueQiaoVersion


    /**
     * 由 [QueQiao] 在 Runtime 创建后回填，用于读取消息前缀。
     */
    var runtime: QueQiaoRuntime? = null
        private set

    @Volatile
    private var dynamicCommandSnapshot: List<DynamicCommandDefinition> = emptyList()

    @Volatile
    private var dynamicCommandActive: Predicate<DynamicCommandDefinition> = Predicate { true }

    val dynamicCommands: List<DynamicCommandDefinition>
        get() {
            val current = dynamicCommandSnapshot
            val active = dynamicCommandActive
            return if (current.all { active.test(it) }) current else current.filter { active.test(it) }
        }

    fun isDynamicCommandActive(definition: DynamicCommandDefinition): Boolean =
        dynamicCommandSnapshot.contains(definition) && dynamicCommandActive.test(definition)

    fun bindRuntime(runtime: QueQiaoRuntime) {
        this.runtime = runtime
    }

    override fun syncDynamicCommands(definitions: List<DynamicCommandDefinition>): PlatformResult<Void> =
        syncDynamicCommands(definitions, BooleanSupplier { true }, Predicate { true })

    @Synchronized
    override fun syncDynamicCommands(
        definitions: List<DynamicCommandDefinition>,
        canCommit: BooleanSupplier,
        isActive: Predicate<DynamicCommandDefinition>
    ): PlatformResult<Void> {
        if (!canCommit.asBoolean) {
            return PlatformResult.failure(PlatformResultCode.FAILED, "动态命令同步已失效")
        }
        dynamicCommandActive = isActive
        dynamicCommandSnapshot = definitions.toList()
        return PlatformResult.success<Void>(null)
    }

    override fun getServerType(): String = ServerTypeConstant.PAPER

    override fun getServerVersion(): String = server.minecraftVersion

    override fun jsonToComponent(json: JsonElement): Component = buildComponent(json)

    override fun getPlayers(): Collection<Player> = server.onlinePlayers.toList()

    override fun getPlayerName(player: Player): String = player.name

    override fun getPlayerUUID(player: Player): UUID = player.uniqueId

    override fun getPlayerModel(player: Player): PlayerModel = getPaperPlayer(player)

    override fun broadcast(component: Component): PlatformResult<Void> {
        server.sendMessage(withPrefix(component))
        return PlatformResult.success<Void>(null)
    }

    override fun sendPrivateMessage(player: Player, component: Component): PlatformResult<Void> {
        player.sendMessage(withPrefix(component))
        return PlatformResult.success<Void>(null)
    }

    override fun sendTitleComponent(
        title: Component?,
        subtitle: Component?,
        fadeIn: Int,
        stay: Int,
        fadeOut: Int
    ): PlatformResult<Void> {
        val times = Title.Times.times(
            Ticks.duration(fadeIn.toLong()),
            Ticks.duration(stay.toLong()),
            Ticks.duration(fadeOut.toLong())
        )
        server.showTitle(Title.title(title ?: Component.empty(), subtitle ?: Component.empty(), times))
        return PlatformResult.success<Void>(null)
    }

    override fun sendActionBarComponent(component: Component): PlatformResult<Void> {
        server.sendActionBar(component)
        return PlatformResult.success<Void>(null)
    }

    override fun executeConsoleCommand(command: String): PlatformResult<Void> {
        return try {
            if (Bukkit.isPrimaryThread()) {
                val ok = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command)
                if (ok) {
                    PlatformResult.success<Void>(null)
                } else {
                    PlatformResult.failure<Void>(PlatformResultCode.FAILED, "命令执行失败")
                }
            } else {
                val future = CompletableFuture<Boolean>()
                Bukkit.getScheduler().runTask(QueQiao.instance, Runnable {
                    try {
                        future.complete(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command))
                    } catch (t: Throwable) {
                        future.completeExceptionally(t)
                    }
                })
                val ok = future.get(5, TimeUnit.SECONDS)
                if (ok) {
                    PlatformResult.success<Void>(null)
                } else {
                    PlatformResult.failure<Void>(PlatformResultCode.FAILED, "命令执行失败")
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            PlatformResult.failure<Void>(PlatformResultCode.FAILED, "执行控制台命令被中断")
        } catch (e: Exception) {
            PlatformResult.failure<Void>(
                PlatformResultCode.FAILED,
                "执行控制台命令失败：" + (e.message ?: e.javaClass.simpleName)
            )
        }
    }

    override fun getWorlds(): PlatformResult<List<WorldModel>> {
        val worlds = server.worlds.map { world ->
            WorldModel(
                world.name,
                dimensionOf(world),
                world.fullTime,
                world.time,
                world.hasStorm(),
                world.isThundering,
                world.difficulty.name,
                world.players.size
            )
        }
        return PlatformResult.success(worlds)
    }

    /**
     * 把 Bukkit 世界环境映射为原版维度 key；自定义环境无法确定原版维度，返回 null。
     */
    private fun dimensionOf(world: World): String? = when (world.environment) {
        World.Environment.NORMAL -> "minecraft:overworld"
        World.Environment.NETHER -> "minecraft:the_nether"
        World.Environment.THE_END -> "minecraft:the_end"
        else -> null
    }

    override fun getServerPerformance(): PlatformResult<ServerPerformance> {
        val tps = server.tps
        val mspt = server.averageTickTime
        // Paper 的 TPS 在追赶 tick 时可能大于 20，统一收敛到 20 上限，与其它平台口径一致
        fun clamp(value: Double?): Double? = value?.coerceAtMost(20.0)
        return PlatformResult.success(
            ServerPerformance(
                TpsInformation(clamp(tps.getOrNull(0)), clamp(tps.getOrNull(1)), clamp(tps.getOrNull(2))),
                mspt
            )
        )
    }

    /**
     * 把 Adventure 的翻译组件拆成 [TranslateModel]，翻译文本由平台翻译服务提供。
     */
    override fun parseTranslateModel(component: Component): TranslateModel {
        if (component !is TranslatableComponent) {
            return TranslateModel(null, null, getComponentText(component))
        }

        val key = component.key()
        val args = component.arguments()

        val childModels = arrayOfNulls<TranslateModel>(args.size)
        val stringsForFormat = arrayOfNulls<Any>(args.size)

        for (i in args.indices) {
            val child = parseTranslateModel(args[i].asComponent())
            childModels[i] = child
            stringsForFormat[i] = child.text
        }

        var finalText = translationService.translate(key, stringsForFormat)

        if (finalText == key) {
            finalText = getComponentText(component)
        } else if (component.children().isNotEmpty()) {
            val builder = StringBuilder(finalText)
            for (child in component.children()) {
                builder.append(parseTranslateModel(child).text)
            }
            finalText = builder.toString()
        }

        return TranslateModel(key, childModels, finalText)
    }

    /**
     * 按配置拼接消息前缀（core 不再代平台拼接）。
     */
    private fun withPrefix(component: Component): Component {
        val prefix: JsonElement = runtime?.messagePrefixJsonElement ?: return component
        return buildComponent(prefix).append(component)
    }
}

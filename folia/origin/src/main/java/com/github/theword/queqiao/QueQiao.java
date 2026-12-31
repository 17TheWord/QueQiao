package com.github.theword.queqiao;

import com.github.theword.queqiao.command.CommandExecutor;
import io.github.theword.queqiao.core.constant.BaseConstant;
import io.github.theword.queqiao.core.runtime.QueQiaoRuntime;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class QueQiao extends JavaPlugin {

    public static JavaPlugin instance;

    private volatile QueQiaoRuntime runtime;

    private volatile PlatformContext platformContext;

    @Override
    public void onEnable() {
        // Folia 在区域开始 tick 前初始化 Runtime，避免 RCON 监听未就绪。
        instance = this;

        Bukkit.getPluginManager().registerEvents(new EventProcessor(this), this);

        PluginCommand command = getCommand(BaseConstant.COMMAND_HEADER);
        if (command != null) {
            CommandExecutor executor = new CommandExecutor(this::getRuntime);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }
    }

    @Override
    public void onDisable() {
        QueQiaoRuntime current = runtime;
        if (current != null) {
            current.shutdown();
        }
    }

    /**
     * 在 RegionizedServerInitEvent 中初始化 Core Runtime（仅执行一次）。
     */
    public synchronized void initRuntime() {
        if (platformContext != null) return;

        PlatformContext context = new PlatformContext(instance.getServer());
        QueQiaoRuntime created = QueQiaoRuntime.create(context);
        context.bindRuntime(created);
        created.start();

        platformContext = context;
        runtime = created;
    }

    public QueQiaoRuntime getRuntime() {
        return runtime;
    }

    public PlatformContext getPlatformContext() {
        return platformContext;
    }
}

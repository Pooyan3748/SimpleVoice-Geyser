package io.github.theodoremeyer.simplevoicegeyser.spigotmc;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.core.api.Platform;
import io.github.theodoremeyer.simplevoicegeyser.core.api.chat.SvgLogger;
import io.github.theodoremeyer.simplevoicegeyser.core.api.data.DataType;
import io.github.theodoremeyer.simplevoicegeyser.core.api.data.SvgFile;
import io.github.theodoremeyer.simplevoicegeyser.core.svc.VoiceChatBridge;
import io.github.theodoremeyer.simplevoicegeyser.spigotmc.impl.BukkitLogger;
import io.github.theodoremeyer.simplevoicegeyser.spigotmc.impl.SvgCommand;
import io.github.theodoremeyer.simplevoicegeyser.spigotmc.impl.SvgListener;
import io.github.theodoremeyer.simplevoicegeyser.spigotmc.impl.data.ConfigFile;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;

public class SvgPlugin extends JavaPlugin implements Platform {

    private SvgCore core;
    private volatile ServerTasks tasks;
    private String mcVersion;
    private final java.util.Set<String> dependencies = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public ServerTasks tasks() { return tasks; }

    @Override
    public void background(Runnable work) {
        tasks.background(work);
    }

    private void updateDependency(String name, boolean enabled) {
        if (enabled) dependencies.add(name);
        else dependencies.remove(name);
    }

    private ConfigFile configFile;

    private BukkitLogger logger;

    //JAVA PLUGIN
    @Override
    public void onLoad() {
        logger = new BukkitLogger(getLogger());
        mcVersion = Bukkit.getBukkitVersion().split("-")[0];

        // Ensure plugin folder exists
        if (!getDataFolder().exists()) {
            boolean success = getDataFolder().mkdirs();
            if (!success) {
                logger.severe("Failed to create plugin data folder at " + getDataFolder().getAbsolutePath());
            }
        }

        // Define config file location
        File file = new File(getDataFolder(), "config.yml");

        // If the config file doesn't exist yet, copy defaults from resources
        if (!file.exists()) {
            saveResource("config.yml", false);
        }

        // Initialize ConfigFile wrapper
        this.configFile = new ConfigFile(file);

        this.core = new SvgCore(this);
    }

    @Override
    public void onEnable() {

        tasks = new ServerTasks(this);
        for (var plugin : Bukkit.getPluginManager().getPlugins()) {
            updateDependency(plugin.getName(), plugin.isEnabled());
        }
        Bukkit.getPluginManager().registerEvents(new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler
            public void enabled(org.bukkit.event.server.PluginEnableEvent event) {
                updateDependency(event.getPlugin().getName(), true);
            }

            @org.bukkit.event.EventHandler
            public void disabled(org.bukkit.event.server.PluginDisableEvent event) {
                updateDependency(event.getPlugin().getName(), false);
            }
        }, this);

        if (!core.init()) {

            logger.severe("Core initialization failed. Disabling plugin.");
            if (isEnabled()) Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        PluginCommand command = getCommand("svg");

        if (command == null) {

            logger.severe("Failed to register command: 'svg' not found in plugin.yml");

            platformDisable();
            return;
        }

        command.setExecutor(new SvgCommand());

        Bukkit.getPluginManager().registerEvents(new SvgListener(), this);
    }

    @Override
    public void onDisable() {
        HandlerList.unregisterAll(this);
        try {
            if (core != null) SvgCore.disable();
        } finally {
            if (tasks != null) tasks.stop();
            dependencies.clear();
        }
    }

    //--------------
    // Platform Impl
    //--------------

    @Override
    public void platformDisable() {
        Bukkit.getPluginManager().disablePlugin(this);
    }

    @Override
    public String getPrefix() {
        return ChatColor.GRAY + "[" + ChatColor.AQUA + "SVG" + ChatColor.GRAY + "] " + ChatColor.RESET;
    }

    @Override
    public String getServerMcVersion() {
        return mcVersion;
    }

    @Override
    public String getServerPlatform() {
        return "spigot";
    }

    @Override
    public VoiceChatBridge registerVcBridge() {

        BukkitVoicechatService service =
                Bukkit.getServicesManager().load(BukkitVoicechatService.class);

        if (service == null) {
            logger.severe("No Voice Chat service found. Disabling plugin.");
            return null;
        }

        VoiceChatBridge bridge = new VoiceChatBridge();

        service.registerPlugin(bridge);

        logger.info("Registered plugin with Simple Voice Chat.");

        return bridge;
    }

    @Override
    public SvgLogger getSvgLogger() {
        return logger;
    }

    @Override
    public SvgFile getFile(DataType type) {
        if (type == DataType.CONFIG) {
            return configFile;
        }
        return null;
    }

    @Override
    public boolean isDependencyEnabled(String name) {
        return dependencies.contains(name);
    }
}

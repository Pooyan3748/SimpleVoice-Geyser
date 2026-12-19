package io.github.theodoremeyer.simplevoicegeyser.spigotmc.impl.sender;

import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.spigotmc.SvgPlugin;
import io.github.theodoremeyer.simplevoicegeyser.core.api.sender.SvgConsole;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;

public class BukkitConsole extends SvgConsole {

    @Override
    public void sendMessage(String message) {
        ((SvgPlugin) SvgCore.getPlatform()).tasks().global(() ->
                Bukkit.getConsoleSender().sendMessage(ChatColor.translateAlternateColorCodes('&', message)));
    }
}

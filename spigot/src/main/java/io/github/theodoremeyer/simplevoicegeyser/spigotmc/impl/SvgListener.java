package io.github.theodoremeyer.simplevoicegeyser.spigotmc.impl;

import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.spigotmc.impl.sender.BukkitPlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

public final class SvgListener implements Listener {
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        BukkitPlayer player = new BukkitPlayer(event.getPlayer());
        SvgCore.getPlayerManager().addPlayer(player);
        try {
            player.start();
        } catch (RuntimeException error) {
            SvgCore.getPlayerManager().removePlayer(player);
            throw error;
        }
        SvgCore.getJoinMessageHandler().sendJoinMessage(player).exceptionally(error -> {
            SvgCore.getLogger().error("Failed to send join message to " + player.getName(), error);
            return null;
        });
    }

    @EventHandler
    public void onLeave(PlayerQuitEvent event) {
        var leaving = event.getPlayer();
        var player = SvgCore.getPlayerManager().getPlayer(leaving.getUniqueId());
        if (player instanceof BukkitPlayer current && current.represents(leaving)) {
            SvgCore.getPlayerManager().removePlayer(player).exceptionally(error -> {
                SvgCore.getLogger().error("Failed to remove " + player.getName(), error);
                return null;
            });
        }
    }
}

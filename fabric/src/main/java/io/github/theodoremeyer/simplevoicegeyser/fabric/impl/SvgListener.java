package io.github.theodoremeyer.simplevoicegeyser.fabric.impl;

import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.fabric.impl.sender.FabricPlayer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

public class SvgListener {

    public SvgListener() {
        register();
    }

    public final void register() {

        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (var player : SvgCore.getPlayerManager().getAllPlayers()) {
                if (player instanceof FabricPlayer login) login.capture();
            }
        });

        // JOIN
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {

            ServerPlayer player = handler.player;

            FabricPlayer fabricPlayer = new FabricPlayer(player);
            fabricPlayer.capture();
            SvgCore.getPlayerManager().addPlayer(fabricPlayer);
            SvgCore.getJoinMessageHandler().sendJoinMessage(fabricPlayer)
                    .exceptionally(throwable -> {
                        SvgCore.getLogger().error("Error sending join message for player " + fabricPlayer.getName(), throwable);
                        return null;
                    });
        });

        // LEAVE
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {

            UUID uuid = handler.player.getUUID();

            FabricPlayer player = (FabricPlayer) SvgCore.getPlayerManager().getPlayer(uuid);

            if (player != null && player.getPlayer() == handler.player) {
                player.isOnline = false;
                SvgCore.getPlayerManager().removePlayer(player)
                        .exceptionally(throwable -> {
                            SvgCore.getLogger().error("Error removing player " + player.getName() + " from player manager", throwable);
                            return null;
                        });
            }
        });
    }
}

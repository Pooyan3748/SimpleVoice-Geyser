package io.github.theodoremeyer.simplevoicegeyser.core.managers;

import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.core.api.sender.SvgPlayer;
import io.github.theodoremeyer.simplevoicegeyser.core.proxy.ProxyControlClient;
import io.github.theodoremeyer.simplevoicegeyser.core.server.connection.ConnectionStates;
import io.github.theodoremeyer.simplevoicegeyser.core.server.connection.SvgConnection;
import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Platform independent Player system
 */
public final class PlayerManager {

    /**
     * Create the player manager
     */
    public PlayerManager() {}

    //PLAYER CACHE
    /**
     * Players by UUID
     */
    public final Map<UUID, SvgPlayer> players = new ConcurrentHashMap<>();

    /**
     * Players by name
     */
    public final Map<String, SvgPlayer> playersByName = new ConcurrentHashMap<>();

    //Get Players
    /**
     * Get a player by uuid
     * @param uuid player's uuid
     * @return SvgPlayer the player
     */
    @Nullable
    public SvgPlayer getPlayer(UUID uuid) {
        return players.get(uuid);
    }

    /**
     * Get a player by name
     * @param name player's name
     * @return SvgPlayer: the player
     */
    @Nullable
    public SvgPlayer getPlayer(String name) {
        return playersByName.get(name);
    }

    /**
     * Get a Collection of all online players
     * @return players
     */
    public Collection<SvgPlayer> getAllPlayers() {
        return Collections.unmodifiableCollection(players.values());
    }

    // Add/Remove Players
    /**
     * Add a player
     * @param player the player to add
     */
    public void addPlayer(SvgPlayer player) {
        SvgPlayer previous;
        synchronized (this) {
            if (stopped) { player.retire(); return; }
            previous = players.put(player.getUniqueId(), player);
            if (previous != null) playersByName.remove(previous.getName(), previous);
            playersByName.put(player.getName(), player);
        }
        if (previous != null && previous != player) {
            previous.retire();
            SvgConnection connection = SvgCore.getConnectionManager().get(previous.getUniqueId());
            if (connection != null && connection.getPlayer() == previous) {
                connection.suspendVoice();
                connection.disconnect(ConnectionStates.DisconnectCodes.REPLACED.getCode(), "Replaced by new login");
            }
        }
    }

    private boolean stopped;

    /** Cancel scheduled work and invalidate every pending login. */
    public void shutdown() {
        java.util.List<SvgPlayer> snapshot;
        synchronized (this) {
            stopped = true;
            snapshot = java.util.List.copyOf(players.values());
            players.clear();
            playersByName.clear();
        }
        for (SvgPlayer player : snapshot) {
            try { player.retire(); }
            catch (RuntimeException failure) { SvgCore.getLogger().error("Failed to retire player", failure); }
        }
    }

    /**
     * Retire exactly one login and notify the proxy.
     * @param player login leaving the server
     * @return completion of the proxy update
     */
    public CompletableFuture<Void> removePlayer(SvgPlayer player) {
        UUID uuid = player.getUniqueId();
        var manager = SvgCore.getConnectionManager();
        SvgConnection connection;
        synchronized (this) {
            if (!players.remove(uuid, player)) return CompletableFuture.completedFuture(null);
            playersByName.remove(player.getName(), player);
            connection = manager.get(uuid);
        }
        player.retire();
        if (connection != null && connection.getPlayer() == player) connection.suspendVoice();
        return ProxyControlClient.updatePlayerState(uuid, player.getName(), false).thenAccept(state -> {
            if (connection == null || connection.getPlayer() != player || manager.get(uuid) != connection) return;
            if (state.changingServer()) {
                connection.sendStatus("Changing server");
            } else {
                manager.disconnect(connection, ConnectionStates.DisconnectCodes.PLAYER_LEAVE.getCode(),
                        "Player left the game.");
            }
        });
    }

    // Is Player Online
    /**
     * If a player is online, by name
     * @param name the player's name
     * @return whether the player is online or not
     */
    public boolean isPlayerOnline(String name) {
        return playersByName.containsKey(name);
    }

    /**
     * If a player is online, by uuid
     * @param uuid player's uuid
     * @return whether the player is online or not
     */
    public boolean isPlayerOnline(UUID uuid) {
        return players.containsKey(uuid);
    }
}

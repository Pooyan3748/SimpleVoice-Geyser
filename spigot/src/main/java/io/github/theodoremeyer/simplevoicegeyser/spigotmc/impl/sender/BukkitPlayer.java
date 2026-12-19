package io.github.theodoremeyer.simplevoicegeyser.spigotmc.impl.sender;

import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.core.api.sender.SvgPlayer;
import io.github.theodoremeyer.simplevoicegeyser.core.audio.AudioPosition;
import io.github.theodoremeyer.simplevoicegeyser.spigotmc.ServerTasks;
import io.github.theodoremeyer.simplevoicegeyser.spigotmc.SvgPlugin;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** One instance per login. Only the entity task and owned events touch the live player. */
public final class BukkitPlayer extends SvgPlayer {
    private static final class Work {
        final Runnable run, reject;
        Work(Runnable run, Runnable reject) {
            this.run = run;
            this.reject = reject;
        }
    }
    private final ArrayBlockingQueue<Work> pending = new ArrayBlockingQueue<>(128);
    private final AtomicBoolean retired = new AtomicBoolean();
    private final ServerTasks tasks;
    private final Player player;
    private final UUID uuid;
    private final String name;
    private volatile AudioPosition sample;
    private volatile Runnable cancel;
    private boolean captureFailed;

    public BukkitPlayer(Player player) {
        tasks = ((SvgPlugin) SvgCore.getPlatform()).tasks();
        this.player = player;
        uuid = player.getUniqueId();
        name = player.getName();
    }

    public void start() {
        capture();
        Runnable stop = tasks.follow(player, this::tick, this::schedulerRetired);
        cancel = stop;
        if (retired.get()) stop.run();
    }

    public boolean represents(Player candidate) {
        return candidate == player;
    }

    @Override public UUID getUniqueId() { return uuid; }
    @Override public String getName() { return name; }
    @Override public AudioPosition audioPosition() { return retired.get() ? null : sample; }
    @Override public boolean ownsPlayer() { return tasks.owned(player); }

    @Override
    public boolean isOnline() {
        return !retired.get() && tasks.active() && SvgCore.getPlayerManager().getPlayer(uuid) == this;
    }

    @Override
    public boolean hasPermission(String permission) {
        return isOnline() && ownsPlayer() && player.hasPermission(permission);
    }

    @Override
    public Object getPlayer() {
        if (!ownsPlayer()) throw new IllegalStateException("Player access outside the owning region");
        return player;
    }

    @Override
    public void chat(String message) {
        execute(() -> player.chat(message));
    }

    @Override
    public void sendMessage(String message) {
        execute(() -> player.sendMessage(ChatColor.translateAlternateColorCodes('&', message)));
    }

    @Override
    public void execute(Runnable action, Runnable rejected) {
        if (!isOnline()) {
            rejected.run();
        } else if (ownsPlayer()) {
            if (player.isOnline()) action.run();
            else rejected.run();
        } else {
            Work work = new Work(action, rejected);
            if (!pending.offer(work) || (!isOnline() && pending.remove(work))) rejected.run();
        }
    }

    private void capture() {
        Location loc = player.getLocation();
        var voice = SvgCore.getConnectionManager().get(uuid);
        boolean bypass = false;
        if (voice != null && voice.isAuthenticated() && voice.getPlayer() == this) {
            var api = SvgCore.getBridge().getVcServerApi();
            var connection = api == null ? null : api.getConnectionOf(uuid);
            bypass = connection != null && AudioPosition.bypass(connection.getGroup());
        }
        sample = new AudioPosition(loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), bypass);
    }

    private void tick() {
        if (!isOnline()) return;
        if (!player.isOnline()) return;
        try {
            capture();
            captureFailed = false;
        } catch (RuntimeException error) {
            sample = null;
            if (!captureFailed) SvgCore.getLogger().error("Failed to sample voice position for " + uuid, error);
            captureFailed = true;
        }
        // Limit the work per tick and keep a continuous uplink from monopolising a region.
        for (int i = 0; i < 32; i++) {
            Work work = pending.poll();
            if (work == null) break;
            try {
                if (isOnline() && player.isOnline()) work.run.run();
                else work.reject.run();
            } catch (RuntimeException e) {
                SvgCore.getLogger().error("Failed to process player work for " + uuid, e);
            }
        }
    }

    private void schedulerRetired() {
        // The retirement hook can run inside entity removal. Only invalidate and dispatch.
        if (retired.compareAndSet(false, true)) {
            tasks.background(() -> {
                drain();
                SvgCore.getPlayerManager().removePlayer(this);
            });
        }
    }

    @Override
    public void retire() {
        retired.set(true);
        Runnable stop = cancel;
        if (stop != null) stop.run();
        drain();
    }

    private void drain() {
        sample = null;
        Work work;
        while ((work = pending.poll()) != null) {
            try { work.reject.run(); }
            catch (RuntimeException error) { SvgCore.getLogger().error("Player cleanup failed for " + uuid, error); }
        }
    }
}

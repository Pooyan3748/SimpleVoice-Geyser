package io.github.theodoremeyer.simplevoicegeyser.fabric.impl.sender;

import io.github.theodoremeyer.simplevoicegeyser.core.audio.AudioPosition;
import net.minecraft.server.MinecraftServer;
import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.core.api.sender.SvgPlayer;
import io.github.theodoremeyer.simplevoicegeyser.fabric.SvgMod;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

public class FabricPlayer extends SvgPlayer {

    private final ServerPlayer player;

    public volatile boolean isOnline = true;
    private final UUID uuid;
    private final String name;
    private final MinecraftServer server;
    private volatile AudioPosition sample;

    public FabricPlayer(ServerPlayer player) {
        this.player = player;
        uuid = player.getUUID();
        name = player.getName().getString();
        server = player.level().getServer();
    }

    @Override
    public UUID getUniqueId() {
        return uuid;
    }

    @Override
    public boolean hasPermission(String permission) {
        try {
            return SvgMod.getLuckPerms().hasPermission(player, permission);
        } catch (Exception e) {
            SvgCore.getLogger().error("[Permissions] Unable to determine permission for '" + permission + "', defaulting to true.");
            SvgCore.getLogger().error("[Permissions] This may be caused by LuckPerms not being installed or an internal error. Please check your logs for more details.", e);
            return true;
        }
    }

    @SuppressWarnings("resource")
    @Override
    public void chat(String message) {
        player.level().getServer().getPlayerList().broadcastSystemMessage(
                Component.literal("<" + getName() + "> " + message),
                false
        );
    }

    @Override
    public boolean isOnline() {
        return isOnline;
    }



    @Override
    public Object getPlayer() {
        return player;
    }

    @Override
    public void sendMessage(String message) {
        execute(() -> player.sendSystemMessage(Component.literal(message)));
    }

    @Override public String getName() { return name; }
    @Override public boolean ownsPlayer() { return server.isSameThread(); }
    @Override public void retire() { isOnline = false; }
    @Override public AudioPosition audioPosition() { return isOnline ? sample : null; }

    @Override
    public void execute(Runnable action, Runnable rejected) {
        if (!isOnline) rejected.run();
        else server.execute(() -> {
            if (isOnline && SvgCore.getPlayerManager().getPlayer(uuid) == this) action.run();
            else rejected.run();
        });
    }

    public void capture() {
        var bridge = SvgCore.getBridge();
        var api = bridge == null ? null : bridge.getVcServerApi();
        var voice = api == null ? null : api.getConnectionOf(uuid);
        sample = new AudioPosition(player.getX(), player.getY(), player.getZ(), player.getYRot(),
                voice != null && AudioPosition.bypass(voice.getGroup()));
    }
}

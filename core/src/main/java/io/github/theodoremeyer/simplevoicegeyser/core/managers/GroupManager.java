package io.github.theodoremeyer.simplevoicegeyser.core.managers;

import java.util.concurrent.CompletableFuture;
import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.Group.Type;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.core.api.chat.SvgColor;
import io.github.theodoremeyer.simplevoicegeyser.core.api.sender.SvgPlayer;
import io.github.theodoremeyer.simplevoicegeyser.core.svc.VoiceChatBridge;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SVG Group System manager
 */
public final class GroupManager {

    /**
     * Interface to group system
     */
    private final VoiceChatBridge bridge;

    /**
     * Groups that are listed/Available
     */
    private final Map<String, CompletableFuture<Group>> creating = new ConcurrentHashMap<>();
    private final Map<String, Group> groups = new ConcurrentHashMap<>(); //list of active groups

    /**
     * Create a group manager to control groups with
     * @param api the bridge to SVG
     */
    public GroupManager(VoiceChatBridge api) {
        this.bridge = api;
    }

    /**
     * Create an SVC Group for SvgPlayer
     * @param player login creating the group
     * @param groupName name of the group being created
     * @param password password of the group, default is 1a2b
     * @param groupType Open, Normal, or Isolated. Default is Open.
     * @param persistent Whether the group stays with no SvgPlayers or not
     * @param created whether to allow join already created groups
     * @return True/False
     */
    public boolean createGroup(SvgPlayer player, String groupName, String password, Type groupType,
                               boolean persistent, boolean created) {
        VoicechatServerApi api = getApi();
        if (api == null || groupName == null || groupName.isBlank() || !player.ownsPlayer() || !player.isOnline()) {
            return false;
        }
        VoicechatConnection connection = api.getConnectionOf(player.getUniqueId());
        if (connection == null) return false;

        // A persistent builder may fire a group event during build(). Reserve the
        // name first. No region may block waiting for a different region to finish.
        CompletableFuture<Group> slot = new CompletableFuture<>();
        CompletableFuture<Group> busy = creating.putIfAbsent(groupName, slot);
        if (busy != null) {
            if (!created) return false;
            var session = SvgCore.getConnectionManager().get(player.getUniqueId());
            busy.thenAccept(group -> {
                if (group == null) return;
                player.execute(() -> {
                    if (api != getApi() || groups.get(groupName) != group || session == null
                            || !session.isAuthenticated()
                            || SvgCore.getConnectionManager().get(player.getUniqueId()) != session) return;
                    VoicechatConnection current = api.getConnectionOf(player.getUniqueId());
                    if (current != null) {
                        current.setGroup(group);
                        player.sendMessage(SvgCore.getPrefix() + SvgColor.DARK_BLUE + "joined Group " + groupName);
                    }
                });
            }).exceptionally(error -> {
                SvgCore.getLogger().error("Failed to join default voice group", error);
                return null;
            });
            return true;
        }

        try {
            Group existing = groups.get(groupName);
            if (existing != null) {
                if (!created) {
                    player.sendMessage(SvgCore.getPrefix() + SvgColor.DARK_RED + "Group " + groupName + " already exists.");
                    return false;
                }
                connection.setGroup(existing);
                player.sendMessage(SvgCore.getPrefix() + SvgColor.DARK_BLUE + "joined Group " + groupName);
                return true;
            }
            Group group;
            try {
                Group.Builder builder = api.groupBuilder().setName(groupName)
                        .setType(groupType == null ? Type.NORMAL : groupType).setPersistent(persistent);
                if (password != null && !password.isEmpty()) builder.setPassword(password);
                group = builder.build();
            } catch (IllegalStateException | IllegalArgumentException invalid) {
                player.sendMessage(SvgCore.getPrefix() + SvgColor.RED + "Invalid group name.");
                return false;
            }
            if (connection.getGroup() != null) {
                player.sendMessage(SvgCore.getPrefix() + SvgColor.RED + "Leaving Group: " + connection.getGroup().getName());
            }
            connection.setGroup(group);
            if (api != getApi()) return false;
            groups.putIfAbsent(group.getName(), group);
            player.sendMessage(SvgCore.getPrefix() + SvgColor.BLUE + "Joined Group: " + group.getName());
            return true;
        } finally {
            creating.remove(groupName, slot);
            slot.complete(groups.get(groupName));
        }
    }

    /**
     * Translate a String to Group Type
     * NOTE: Returns A default group type: OPEN
     * @param string the translatable String
     * @return The group type
     */
    public Type stringToType(String string) {
        if ("isolated".equalsIgnoreCase(string)) {
            return Type.ISOLATED;
        } else if ("normal".equalsIgnoreCase(string)) {
            return Type.NORMAL;
        } else {
            return Type.OPEN; // Default to OPEN if no type specified.
        }
    }

    /**
     * Set svgPlayer Group
     * @param svgPlayer svgPlayer affected
     * @param groupName uuid of the group, fetched by group.getName or by groups
     * @param password password of the group
     * @return True/False
     */
    public boolean joinGroup(SvgPlayer svgPlayer, String groupName, String password) {
        if (!svgPlayer.ownsPlayer() || !svgPlayer.isOnline()) return false;

        if (!svgPlayer.hasPermission("svg.vc.group.join")) {
            svgPlayer.sendMessage(SvgCore.getPrefix() + SvgColor.RED +
                    "You do not have permission to join groups.");
            return false;
        }

        VoicechatServerApi api = getApi();
        if (api == null) return false;
        VoicechatConnection connection = api.getConnectionOf(svgPlayer.getUniqueId());

        if (connection == null) {
            SvgCore.getLogger().warning("[SVG] No voice connection found for svgPlayer "
                    + svgPlayer.getName());
            return false;
        }

        if (groupName == null) {
            SvgCore.getLogger().warning("[SVG] svgPlayer " + svgPlayer.getName()
                    + " attempted to join group with null name.");
            return false;
        }

        Group group = groups.get(groupName);

        if (group == null) {
            SvgCore.getLogger().warning("[SVG] Unknown group '" + groupName
                    + "' requested by " + svgPlayer.getName());
            return false;
        }

        String groupPassword = null;

        try {
            Field groupField = group.getClass().getDeclaredField("group");
            groupField.setAccessible(true);
            Object groupObject = groupField.get(group);

            Field passwordField = groupObject.getClass()
                    .getDeclaredField("password");
            passwordField.setAccessible(true);

            groupPassword = (String) passwordField.get(groupObject);

        } catch (Throwable e) {
            SvgCore.getLogger().warning("[SVG] Failed to reflect password of group '"
                    + group.getName() + "' (" + group.getId() + "): " + e.getMessage());
        }

        if (group.hasPassword() && groupPassword == null) return false;
        // Handle password check safely
        if (groupPassword != null) {

            if (password == null) {
                return false;
            }

            if (!groupPassword.equals(password)) {
                return false;
            }
        }

        // Leave previous group
        if (connection.isInGroup()) {
            SvgCore.getLogger().debug("[SVG] " + svgPlayer.getName()
                    + " left group " + connection.getGroup().getName());
            svgPlayer.sendMessage("You left group: "
                    + connection.getGroup().getName());
        }

        connection.setGroup(group);

        SvgCore.getLogger().debug("[SVG]" + svgPlayer.getName()
                + " successfully joined group '" + groupName + "'");

        return true;
    }

    /**
     * Get a list of all known group names
     * @return the list of group names
     */
    public List<String> getGroupNames() {
        List<String> names = new ArrayList<>();

        for (Group group : groups.values()) {
            names.add(group.getName());
        }
        return names;
    }
    /**
     * Returns the name of the current group the SvgPlayer is in
     * @param SvgPlayer the SvgPlayer to get for
     * @return the group's name
     */
    public Optional<String> getJoinedGroupName(SvgPlayer SvgPlayer) {
        if (!SvgPlayer.ownsPlayer() || !SvgPlayer.isOnline()) return Optional.empty();
        VoicechatServerApi api = getApi();
        if (api == null) return Optional.empty();

        VoicechatConnection connection = api.getConnectionOf(SvgPlayer.getUniqueId());
        if (connection == null || !connection.isInGroup()) return Optional.empty();

        Group group = connection.getGroup();
        if (group == null) return Optional.empty();

        return Optional.ofNullable(group.getName());
    }
    /**
     * Removes SvgPlayer from any group
     * @param SvgPlayer SvgPlayer to leave a group
     */
    public void leaveGroup(SvgPlayer SvgPlayer) {
        if (!SvgPlayer.ownsPlayer() || !SvgPlayer.isOnline()) return;
        VoicechatServerApi api = getApi();
        if (api == null) return;

        VoicechatConnection connection = api.getConnectionOf(SvgPlayer.getUniqueId());
        if (connection == null) return; //if SvgPlayer exists

        connection.setGroup(null); //set the SvgPlayers group to a group that doesn't exist
        SvgPlayer.sendMessage("[SVG] You left your group.");
    }

    /**
     * Simply return whether the SvgPlayer is in a group
     * @param SvgPlayer SvgPlayer is/isn't in group
     * @return whether the player is in a group
     */
    public boolean isInGroup(SvgPlayer SvgPlayer) {
        if (!SvgPlayer.ownsPlayer() || !SvgPlayer.isOnline()) return false;
        VoicechatServerApi api = getApi();
        if (api == null) return false;

        VoicechatConnection connection = api.getConnectionOf(SvgPlayer.getUniqueId());
        if (connection == null) return false;

        return connection.isInGroup();
    }

    /**
     * Easy way to get the SVC Api.
     * @return VoicechatServerApi the SimpleVoiceChat api
     */
    private VoicechatServerApi getApi() {
        return bridge.getVcServerApi();
    }

    /**
     * Easy way to see if a SvgPlayer can create the group type
     * @param svgPlayer the player to check
     * @param type the type of group to check
     * @param persistent whether the group is persistent
     * @return whether they can create it or not
     */
    public boolean canCreate(SvgPlayer svgPlayer, String type, boolean persistent) {

        if (type.equalsIgnoreCase("isolated")
                && !svgPlayer.hasPermission("svg.vc.group.type.isolated")) {
            return false;

        } else return !persistent
                || svgPlayer.hasPermission("svg.vc.group.setpersistent");
    }

    /**
     * Add a known Group
     * @param group the group to add
     */
    public void addGroup(Group group) {
        groups.put(group.getName(), group);
    }

    /**
     * Remove a group from the manager
     * @param group the group to remove
     */
    public void removeGroup(Group group) {
        groups.computeIfPresent(group.getName(), (key, current) ->
                current.getId().equals(group.getId()) ? null : current);
    }

    /** Invalidate groups on a voice server restart. */
    public void clear() { groups.clear(); }
}

package io.github.theodoremeyer.simplevoicegeyser.core.svc;

import io.github.theodoremeyer.simplevoicegeyser.core.managers.GroupManager;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.CreateGroupEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.RemoveGroupEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;

/**
 * The Class Bridging with Simple Voice Chat
 */
public class VoiceChatBridge implements VoicechatPlugin {

    private volatile VoicechatServerApi serverApi;
    private GroupManager groups;
    private boolean stopped;

    /**
     * Attach the group cache even if the server already started.
     * @param manager cache receiving voice group events
     */
    public synchronized void attach(GroupManager manager) {
        groups = manager;
        if (serverApi != null) serverApi.getGroups().forEach(manager::addGroup);
    }

    /** Ignore further callbacks and release server references. */
    public synchronized void stop() {
        stopped = true;
        serverApi = null;
        groups = null;
    }

    /**
     * No arg constructor
     */
    public VoiceChatBridge() {}

    @Override
    public String getPluginId() {
        return "SimpleVoice-Geyser";
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        SvgCore.getLogger().warning("[VCBridge] Registering events...");
        registration.registerEvent(VoicechatServerStartedEvent.class, this::onVoicechatStarted);
        registration.registerEvent(VoicechatServerStoppedEvent.class, event -> {
            synchronized (this) {
                if (stopped) return;
                serverApi = null;
                if (groups != null) groups.clear();
            }
            SvgCore.getConnectionManager().voiceStopped();
        });
        registration.registerEvent(CreateGroupEvent.class, this::onGroupCreated);
        registration.registerEvent(RemoveGroupEvent.class, this::onGroupRemoved);
    }

    @Override
    public void initialize(VoicechatApi api) {
        SvgCore.getLogger().info("[VCBridge] VoiceChat API initialized");
    }

    private synchronized void onVoicechatStarted(VoicechatServerStartedEvent event) {
        if (stopped) return;
        serverApi = event.getVoicechat();
        if (groups != null) serverApi.getGroups().forEach(groups::addGroup);
        SvgCore.getLogger().info("[VCBridge] Voice chat server started: " + serverApi);
    }

    private synchronized void onGroupCreated(CreateGroupEvent event) {
        if (groups != null && event.getGroup() != null) groups.addGroup(event.getGroup());
    }

    private synchronized void onGroupRemoved(RemoveGroupEvent event) {
        if (groups != null && event.getGroup() != null) groups.removeGroup(event.getGroup());
    }

    /**
     * Get the Server API of SVC
     * @return the server API, or null if the server hasn't started yet.
     */
    public VoicechatServerApi getVcServerApi() {
        return serverApi;
    }
}

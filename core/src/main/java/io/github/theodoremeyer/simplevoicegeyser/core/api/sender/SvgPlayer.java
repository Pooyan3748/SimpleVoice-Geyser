package io.github.theodoremeyer.simplevoicegeyser.core.api.sender;

import java.util.UUID;

/**
 * Class to 'represent' a player across multiple platforms
 */
public abstract class SvgPlayer extends Sender {

    /**
     * Create a representation of a player
     */
    public SvgPlayer() {}

    /**
     * Get the Player's UUID
     * @return player's uuid
     */
    public abstract UUID getUniqueId();

    /**
     * Does the player have a permission
     * please return true if unable to get whether they can or not,
     *            then log to console that you did that.
     * @param permission the permission to check
     * @return whether they have it
     */
    public abstract boolean hasPermission(String permission);

    /**
     * Have the player chat to everyone
     * @param message the message to chat
     */
    public abstract void chat(String message);

    /**
     * Is the player online
     * @return whether they are online
     */
    public abstract boolean isOnline();

    /**
     * Allows to get the Platform's player instance if needed
     * @return the Player
     */
    public abstract Object getPlayer();

    /**
     * Schedule work for this login.
     * @param action player work on the owning thread
     * @param rejected cleanup that requires no player access
     */
    public void execute(Runnable action, Runnable rejected) {
        if (isOnline()) action.run();
        else rejected.run();
    }

    /**
     * Schedule best-effort work.
     * @param action player work on the owning thread
     */
    public final void execute(Runnable action) {
        execute(action, () -> {});
    }

    /**
     * Check thread ownership.
     * @return whether live player access is allowed
     */
    public boolean ownsPlayer() { return true; }

    /**
     * Read the last published position.
     * @return an immutable sample or null
     */
    public io.github.theodoremeyer.simplevoicegeyser.core.audio.AudioPosition audioPosition() {
        return null;
    }

    /** Retire pending work when a player leaves or the plugin shuts down. */
    public void retire() {}
}

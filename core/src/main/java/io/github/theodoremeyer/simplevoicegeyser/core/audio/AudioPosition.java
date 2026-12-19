package io.github.theodoremeyer.simplevoicegeyser.core.audio;

import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.Position;

/**
 * Immutable listener or source sample.
 * @param x east coordinate
 * @param y vertical coordinate
 * @param z south coordinate
 * @param yaw heading in degrees
 * @param bypassDistance whether the listener is in a non-proximity group
 */
public record AudioPosition(double x, double y, double z, double yaw, boolean bypassDistance)
        implements Position {
    @Override public double getX() { return x; }
    @Override public double getY() { return y; }
    @Override public double getZ() { return z; }

    /**
     * Determine the distance policy from an owned group snapshot.
     * @param group current group or null
     * @return whether to skip distance attenuation
     */
    public static boolean bypass(Group group) {
        return group != null && (group.getType() == Group.Type.NORMAL || group.getType() == Group.Type.ISOLATED);
    }
}

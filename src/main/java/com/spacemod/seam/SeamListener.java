package com.spacemod.seam;

import com.spacemod.planet.RigidMap;

/** Implemented on ServerGamePacketListenerImpl by a mixin: moves its anti-cheat bookkeeping rigidly. */
public interface SeamListener {
    /** Every tracked position p becomes to + rot(p - from). */
    void spacemod$transform(RigidMap rot, double fromX, double fromZ, double toX, double toZ);
}

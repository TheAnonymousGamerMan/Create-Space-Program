package com.spacemod.client;

import java.nio.ByteBuffer;

/** Relative RAWMOUSE records on x64 Windows. Coordinates are signed and
 * measured in counts, before Minecraft applies sensitivity or smoothing. */
final class MouseBatch {
    static final int HEADER = 24, SIZE = 48;
    long dx, dy;

    boolean read(ByteBuffer input, int count) {
        dx = dy = 0;
        if (count < 0 || count > input.limit() / SIZE) return false;
        for (int i = 0; i < count; i++) {
            int at = i * SIZE;
            if (input.getInt(at) != 0 || input.getInt(at + 4) != SIZE
                    || (input.getShort(at + HEADER) & 1) != 0) return false;
            dx += input.getInt(at + HEADER + 12);
            dy += input.getInt(at + HEADER + 16);
        }
        return true;
    }
}

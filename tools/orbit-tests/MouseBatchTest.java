package com.spacemod.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Synthetic Windows x64 RAWMOUSE reports. No native library or window required. */
public class MouseBatchTest {
    public static void main(String[] args) {
        ByteBuffer data = ByteBuffer.allocate(1024 * 48).order(ByteOrder.LITTLE_ENDIAN);
        MouseBatch batch = new MouseBatch();
        for (int i = 0; i < 1024; i++) {
            int at = i * 48;
            data.putInt(at + 4, 48);
            data.putInt(at + 36, i % 2 == 0 ? -43 : 46);
            data.putInt(at + 40, -9);
        }
        if (!batch.read(data, 1024) || batch.dx != 1536 || batch.dy != -9216)
            throw new AssertionError("relative totals");
        if (!batch.read(data, 0) || batch.dx != 0 || batch.dy != 0) throw new AssertionError("stale movement");
        if (batch.read(data, -1) || batch.read(data, 1025)) throw new AssertionError("invalid count");
        data.putShort(24, (short) 1);
        if (batch.read(data, 1)) throw new AssertionError("absolute coordinates");
        data.putShort(24, (short) 0);
        data.putInt(0, 2);
        if (batch.read(data, 1)) throw new AssertionError("non-mouse data");
        data.putInt(0, 0);
        data.putInt(4, 40);
        if (batch.read(data, 1)) throw new AssertionError("invalid record size");
        System.out.println("1024 relative reports and fallback checks passed");
    }
}

package com.spacemod.client;

import com.spacemod.mixin.client.MouseHandlerInvoker;
import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import net.minecraft.client.MouseHandler;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Use only the raw mouse already registered by GLFW for this window.
 * No device registration or background input. Leave ordinary Win32 messages
 * (including buttons, wheel, focus and key events) to GLFW. */
final class WindowsMouse {
    private interface Api extends Library {
        int GetRegisteredRawInputDevices(Pointer devices, Pointer count, int size);
        int GetRawInputBuffer(Pointer buffer, Pointer size, int headerSize);
    }

    private static final Api API = Native.load("user32", Api.class);
    private static final Memory DEVICE = new Memory(16);
    private static final Memory LENGTH = new Memory(4);
    private static final Memory DATA = new Memory(MouseBatch.SIZE * 1024);
    private static final ByteBuffer BYTES = DATA.getByteBuffer(0, DATA.size()).order(ByteOrder.LITTLE_ENDIAN);
    private static final MouseBatch BATCH = new MouseBatch();
    private static final double[] X = new double[1], Y = new double[1];

    static int drain(long window, MouseHandler mouse) {
        // GetRawInputBuffer drains the calling thread's raw queue. Never use
        // it if any other device, window or registration could be involved.
        LENGTH.setInt(0, 1);
        if (API.GetRegisteredRawInputDevices(DEVICE, LENGTH, 16) != 1
                || DEVICE.getShort(0) != 1 || DEVICE.getShort(2) != 2
                || DEVICE.getInt(4) != 0 || DEVICE.getLong(8) != GLFWNativeWin32.glfwGetWin32Window(window)) return -1;
        LENGTH.setInt(0, (int) DATA.size());
        int count = API.GetRawInputBuffer(DATA, LENGTH, MouseBatch.HEADER);
        if (count == 0) return 0;
        if (!BATCH.read(BYTES, count)) throw new IllegalStateException("Unsupported raw mouse record");
        if (BATCH.dx != 0 || BATCH.dy != 0) {
            // With the cursor disabled GLFW maintains a virtual position. Keep
            // it aligned so any subsequent unbuffered callbacks remain continuous.
            GLFW.glfwGetCursorPos(window, X, Y);
            double x = X[0] + BATCH.dx, y = Y[0] + BATCH.dy;
            GLFW.glfwSetCursorPos(window, x, y);
            ((MouseHandlerInvoker) mouse).spacemod$move(window, x, y);
        }
        return count;
    }
}

package com.spacemod.content;

import com.simibubi.create.Create;
import com.simibubi.create.content.redstone.link.IRedstoneLinkable;
import com.simibubi.create.content.redstone.link.RedstoneLinkNetworkHandler.Frequency;
import com.spacemod.flight.Craft;
import net.createmod.catnip.data.Couple;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

/** One virtual Create transmitter per configured control. Only powered links join the network. */
public final class FlightLinks {
    public enum Control {
        PITCH_DOWN("Pitch down"), PITCH_UP("Pitch up"), YAW_LEFT("Yaw left"), YAW_RIGHT("Yaw right"),
        ROLL_LEFT("Roll left"), ROLL_RIGHT("Roll right"), THROTTLE("Throttle");

        public final String label;
        Control(String label) { this.label = label; }

        int power(Craft c) {
            double value = switch (this) {
                case PITCH_DOWN -> -c.pitch;
                case PITCH_UP -> c.pitch;
                case YAW_LEFT -> -c.yaw;
                case YAW_RIGHT -> c.yaw;
                case ROLL_LEFT -> -c.roll;
                case ROLL_RIGHT -> c.roll;
                case THROTTLE -> c.throttle;
            };
            return (int) Math.round(15 * Math.clamp(value, 0, 1));
        }
    }

    public static final int COUNT = Control.values().length;
    private final Transmitter[] outputs = new Transmitter[COUNT];

    static FlightLinks create(FlightComputerBlockEntity owner, ItemStack[] pairs) {
        FlightLinks links = null;
        for (Control control : Control.values()) {
            int i = control.ordinal() * 2;
            if (pairs[i].isEmpty() && pairs[i + 1].isEmpty()) continue;
            if (links == null) links = new FlightLinks();
            links.outputs[control.ordinal()] = new Transmitter(owner, control,
                    Couple.create(Frequency.of(pairs[i]), Frequency.of(pairs[i + 1])));
        }
        return links;
    }

    void drive(ServerLevel level, Craft craft) {
        for (Transmitter link : outputs)
            if (link != null) link.set(level, craft == null ? 0 : link.control.power(craft));
    }

    private static final class Transmitter implements IRedstoneLinkable {
        final FlightComputerBlockEntity owner;
        final Control control;
        final Couple<Frequency> key;
        int power;

        Transmitter(FlightComputerBlockEntity owner, Control control, Couple<Frequency> key) {
            this.owner = owner;
            this.control = control;
            this.key = key;
        }

        void set(ServerLevel level, int next) {
            if (next == power) return;
            boolean active = power > 0;
            power = next;
            var network = Create.REDSTONE_LINK_NETWORK_HANDLER;
            if (!active) network.addToNetwork(level, this);
            else if (next == 0) network.removeFromNetwork(level, this);
            else network.updateNetworkOf(level, this);
        }

        public int getTransmittedStrength() { return power; }
        public void setReceivedStrength(int power) {}
        public boolean isListening() { return false; }
        public boolean isAlive() { return power > 0 && !owner.isRemoved(); }
        public Couple<Frequency> getNetworkKey() { return key; }
        public BlockPos getLocation() { return owner.getBlockPos(); }
    }
}

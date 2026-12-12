package com.spacemod.content;

import com.spacemod.SpaceMod;
import dev.ryanhcode.sable.Sable;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.joml.Vector3d;

import java.util.function.Supplier;

/** The inventory is a read-only palette. Only slot indices travel back to the server. */
public final class FlightComputerMenu extends AbstractContainerMenu {
    public static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, "spacemod");
    public static final Supplier<MenuType<FlightComputerMenu>> TYPE = MENUS.register("flight_computer",
            () -> IMenuTypeExtension.create(FlightComputerMenu::new));
    public static final int MAX_NAME = 32, SLOTS = FlightLinks.COUNT * 2;
    public static final byte KEEP = -1, CLEAR = -2;
    private final FlightComputerBlockEntity computer;
    public final ItemStack[] original = new ItemStack[SLOTS];
    public final String name;

    static String cleanName(String name) {
        String clean = net.minecraft.util.StringUtil.filterText(name).strip();
        return clean.substring(0, Math.min(clean.length(), MAX_NAME));
    }

    static void open(ServerPlayer player, FlightComputerBlockEntity computer) {
        player.openMenu(new SimpleMenuProvider((id, inv, p) -> new FlightComputerMenu(id, computer),
                Component.translatable("block.spacemod.flight_computer")), buf -> {
            buf.writeUtf(computer.shipName(), MAX_NAME);
            for (ItemStack stack : computer.frequencies) ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, stack);
        });
    }

    private FlightComputerMenu(int id, FlightComputerBlockEntity computer) {
        super(TYPE.get(), id);
        this.computer = computer;
        name = computer.shipName();
        System.arraycopy(computer.frequencies, 0, original, 0, SLOTS);
    }

    private FlightComputerMenu(int id, Inventory inv, RegistryFriendlyByteBuf buf) {
        super(TYPE.get(), id);
        computer = null;
        name = buf.readUtf(MAX_NAME);
        for (int i = 0; i < SLOTS; i++) original[i] = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
    }

    @Override
    public boolean stillValid(Player player) {
        if (computer == null) return true;
        var level = player.level();
        var pos = computer.getBlockPos();
        if (!player.mayBuild() || level != computer.getLevel() || computer.isRemoved()
                || !level.isLoaded(pos) || level.getBlockEntity(pos) != computer) return false;
        if (player.canInteractWithBlock(pos, 1)) return true;
        // Sable stores assembled blocks in a remote plot.
        var ship = Sable.HELPER.getContaining(computer);
        if (ship == null) return false;
        var pose = ship.logicalPose();
        var center = new Vector3d(pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5).sub(pose.rotationPoint());
        pose.orientation().transform(center);
        center.add(pose.position());
        return player.getEyePosition().distanceToSqr(center.x, center.y, center.z) <= Math.pow(player.blockInteractionRange() + 2, 2);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) { return ItemStack.EMPTY; }

    public record Save(int id, String name, byte[] slots) implements CustomPacketPayload {
        public static final Type<Save> TYPE = new Type<>(SpaceMod.id("computer_save"));
        public static final StreamCodec<FriendlyByteBuf, Save> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.id);
            buf.writeUtf(p.name, MAX_NAME);
            buf.writeByteArray(p.slots);
        }, buf -> new Save(buf.readVarInt(), buf.readUtf(MAX_NAME), buf.readByteArray(SLOTS)));

        @Override public Type<Save> type() { return TYPE; }

        public void apply(ServerPlayer player) {
            if (!(player.containerMenu instanceof FlightComputerMenu menu) || id != menu.containerId
                    || slots.length != SLOTS || !menu.stillValid(player)) return;
            ItemStack[] pairs = menu.original.clone();
            for (int i = 0; i < SLOTS; i++) {
                int slot = slots[i];
                if (slot == KEEP) continue;
                if (slot == CLEAR) { pairs[i] = ItemStack.EMPTY; continue; }
                if (slot < 0 || slot >= 36) return;
                ItemStack sample = player.getInventory().getItem(slot);
                if (sample.isEmpty()) return;
                // Create frequencies only compare the item and dye. Never copy container contents.
                pairs[i] = new ItemStack(sample.getItem());
                if (sample.has(DataComponents.DYED_COLOR))
                    pairs[i].set(DataComponents.DYED_COLOR, sample.get(DataComponents.DYED_COLOR));
            }
            menu.computer.configure(cleanName(name), pairs);
        }
    }
}

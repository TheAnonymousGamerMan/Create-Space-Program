package com.spacemod.client.flight;

import com.spacemod.content.FlightComputerMenu;
import com.spacemod.content.FlightLinks;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Arrays;

public final class FlightComputerScreen extends AbstractContainerScreen<FlightComputerMenu> {
    private static final int PAIR_X = 81, ITEMS_X = 132, ROW_Y = 61;
    private static final FlightLinks.Control[] CONTROLS = FlightLinks.Control.values();
    private final Inventory inventory;
    private final byte[] choices = new byte[FlightComputerMenu.SLOTS];
    private EditBox name;
    private int selected = 0;

    public FlightComputerScreen(FlightComputerMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.inventory = inventory;
        imageWidth = 304;
        imageHeight = 208;
        Arrays.fill(choices, FlightComputerMenu.KEEP);
    }

    @Override
    protected void init() {
        super.init();
        String value = name == null ? menu.name : name.getValue();
        name = new EditBox(font, leftPos + 83, topPos + 22, 211, 17, Component.literal("Ship name"));
        name.setMaxLength(FlightComputerMenu.MAX_NAME);
        name.setHint(Component.literal("Unnamed ship"));
        name.setValue(value);
        addRenderableWidget(name);
        addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose())
                .bounds(leftPos + ITEMS_X, topPos + 179, 78, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Save"), b -> save())
                .bounds(leftPos + 215, topPos + 179, 79, 20).build());
    }

    private void save() {
        PacketDistributor.sendToServer(new FlightComputerMenu.Save(menu.containerId, name.getValue(), choices.clone()));
        onClose();
    }

    private ItemStack sample(int i) {
        int slot = choices[i];
        return slot == FlightComputerMenu.KEEP ? menu.original[i]
                : slot == FlightComputerMenu.CLEAR ? ItemStack.EMPTY : inventory.getItem(slot);
    }

    private static int itemIndex(int cell) { return (cell + 9) % 36; }

    private static int cell(double x, double y, int start, int columns, int count, int step) {
        if (x < start || y < ROW_Y || x >= start + 18 * columns) return -1;
        int index = (int) ((y - ROW_Y) / step) * columns + (int) ((x - start) / 18);
        return index < count && (y - ROW_Y) % step < 18 ? index : -1;
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        double dx = x - leftPos, dy = y - topPos;
        int pair = cell(dx, dy, PAIR_X, 2, choices.length, 20);
        int item = cell(dx, dy, ITEMS_X, 9, 36, 18);
        if (pair >= 0 || item >= 0) {
            setFocused(null);
            if (pair >= 0) {
                selected = pair;
                if (button == 1) choices[pair] = FlightComputerMenu.CLEAR;
            } else if (button == 0 && !inventory.getItem(itemIndex(item)).isEmpty()) {
                choices[selected] = (byte) itemIndex(item);
                if (selected % 2 == 0) selected++;
            }
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == 257 || key == 335) { save(); return true; }
        if (name.isFocused() && key != 256) return name.keyPressed(key, scan, modifiers) || name.canConsumeInput();
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int x, int y) {}

    @Override
    protected void renderBg(GuiGraphics g, float partial, int mouseX, int mouseY) {
        int x = leftPos, y = topPos;
        g.fill(x, y, x + imageWidth, y + imageHeight, 0xFF18212A);
        g.renderOutline(x, y, imageWidth, imageHeight, 0xFF6D8494);
        g.fill(x + 1, y + 1, x + 303, y + 17, 0xFF344857);
        g.drawString(font, title, x + 10, y + 5, 0xFFFFFFFF);
        g.drawString(font, "Ship name", x + 10, y + 27, 0xFFDAE7EE, false);
        g.fill(x + 124, y + 46, x + 125, y + 198, 0xFF425563);
        g.drawString(font, "Redstone Links", x + 10, y + 48, 0xFFFFC577, false);
        g.drawString(font, "Inventory", x + ITEMS_X, y + 48, 0xFF9DE5F6, false);
        for (int i = 0; i < CONTROLS.length; i++) {
            int row = y + ROW_Y + i * 20;
            g.drawString(font, CONTROLS[i].label, x + 10, row + 5, selected / 2 == i ? 0xFFFFC577 : 0xFFDAE7EE, false);
            for (int j = 0; j < 2; j++) {
                int k = 2 * i + j;
                icon(g, sample(k), x + PAIR_X + j * 18, row, mouseX, mouseY, k == selected);
            }
        }
        for (int i = 0; i < 36; i++)
            icon(g, inventory.getItem(itemIndex(i)), x + ITEMS_X + i % 9 * 18, y + ROW_Y + i / 9 * 18, mouseX, mouseY, false);
        g.drawString(font, "Select a link slot, then", x + ITEMS_X, y + 140, 0xFFDAE7EE, false);
        g.drawString(font, "click an item to copy it.", x + ITEMS_X, y + 151, 0xFFDAE7EE, false);
        g.drawString(font, "Right-click a slot to clear.", x + ITEMS_X, y + 164, 0xFFA4BBCB, false);
    }

    private static void icon(GuiGraphics g, ItemStack stack, int x, int y, int mx, int my, boolean active) {
        boolean hover = mx >= x && mx < x + 18 && my >= y && my < y + 18;
        g.fill(x, y, x + 18, y + 18, active ? 0xFFFFB64F : hover ? 0xFFA7E6FF : 0xFF405465);
        g.fill(x + 1, y + 1, x + 17, y + 17, hover ? 0xFF344857 : 0xFF10161D);
        g.renderItem(stack, x + 1, y + 1);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partial) {
        super.render(g, mx, my, partial);
        int item = cell(mx - leftPos, my - topPos, ITEMS_X, 9, 36, 18);
        int pair = cell(mx - leftPos, my - topPos, PAIR_X, 2, choices.length, 20);
        if (item >= 0 && !inventory.getItem(itemIndex(item)).isEmpty())
            g.renderTooltip(font, inventory.getItem(itemIndex(item)).getHoverName(), mx, my);
        if (pair >= 0) {
            var stack = sample(pair);
            String text = CONTROLS[pair / 2].label + " / " + (pair % 2 + 1) + "  ·  ";
            g.renderTooltip(font, Component.literal(text).append(stack.isEmpty() ? Component.literal("Empty") : stack.getHoverName()), mx, my);
        }
    }
}

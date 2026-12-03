package org.texboobcat.wcpu.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import org.texboobcat.wcpu.region.RegionThrottle;

import java.util.List;

// The popup with actions for one region. Actions are ordinary commands, so the server applies its
// usual permission checks and replies in chat.
final class MonitorMenu {

    private static final int WIDTH = 168;
    private static final int ROW = 16;
    private static final int ROWS = 5;

    private final int regionId;
    private final String dimension;
    private final boolean russian;
    private final int x;
    private final int y;
    // Shown at once; the next snapshot from the server confirms it.
    private int rung;
    private boolean isolated;

    MonitorMenu(int regionId, String dimension, boolean russian, int x, int y, int rung,
                boolean isolated) {
        this.regionId = regionId;
        this.dimension = dimension;
        this.russian = russian;
        this.x = x;
        this.y = y;
        this.rung = rung;
        this.isolated = isolated;
    }

    static int width() {
        return WIDTH;
    }

    static int height() {
        return ROWS * ROW + 4;
    }

    private String tr(String english, String translated) {
        return this.russian ? translated : english;
    }

    void draw(GuiGraphics g, Font font, int mouseX, int mouseY) {
        g.pose().pushPose();
        g.pose().translate(0, 0, 400);
        g.fill(this.x, this.y, this.x + WIDTH, this.y + height(), MonitorStyle.RAISED);
        g.renderOutline(this.x, this.y, WIDTH, height(), MonitorStyle.ACCENT);
        int hovered = row(mouseX, mouseY);
        if (hovered > 1) {
            g.fill(this.x + 1, top(hovered), this.x + WIDTH - 1, top(hovered) + ROW,
                MonitorStyle.HOVER);
        }
        List<String> texts = List.of(
            tr("Region", "Регион") + " #" + this.regionId,
            tr("Rate", "Частота") + ": " + (this.rung < 0 ? tr("auto", "авто")
                : RegionThrottle.rungLabels().get(this.rung)),
            tr("Release the rate", "Снять закрепление"),
            tr("Own task", "Отдельная задача") + ": "
                + (this.isolated ? tr("on", "вкл") : tr("off", "выкл")),
            tr("Teleport there", "Телепорт туда"));
        for (int i = 0; i < ROWS; i++) {
            g.drawString(font, texts.get(i), this.x + 6, top(i) + 4,
                i == 0 ? MonitorStyle.MUTED : MonitorStyle.TEXT, false);
        }
        step(g, font, this.x + WIDTH - 36, "−");
        step(g, font, this.x + WIDTH - 19, "+");
        g.pose().popPose();
    }

    private void step(GuiGraphics g, Font font, int left, String label) {
        g.fill(left, top(1) + 1, left + 15, top(1) + ROW - 1, MonitorStyle.HOVER);
        g.drawCenteredString(font, label, left + 8, top(1) + 4, MonitorStyle.TEXT);
    }

    private int top(int row) {
        return this.y + 2 + row * ROW;
    }

    private int row(double mouseX, double mouseY) {
        if (mouseX < this.x || mouseX >= this.x + WIDTH || mouseY < top(0) || mouseY >= top(ROWS)) {
            return -1;
        }
        return (int) (mouseY - top(0)) / ROW;
    }

    // False when the menu should close: a click outside, or leaving by teleport.
    boolean click(double mouseX, double mouseY) {
        switch (row(mouseX, mouseY)) {
            case -1 -> {
                return false;
            }
            case 1 -> changeRate(mouseX);
            case 2 -> {
                this.rung = -1;
                run("throttle clear " + this.regionId);
            }
            case 3 -> {
                this.isolated = !this.isolated;
                run("region " + this.regionId + " isolate " + (this.isolated ? "on" : "off"));
            }
            case 4 -> {
                run("region " + this.regionId + " tp");
                Minecraft.getInstance().setScreen(null);
                return false;
            }
            default -> {
            }
        }
        return true;
    }

    // Minus is the next slower step, plus the next faster one; above 3/4 is the automatic policy.
    private void changeRate(double mouseX) {
        int direction;
        if (mouseX >= this.x + WIDTH - 19) {
            direction = -1;
        } else if (mouseX >= this.x + WIDTH - 36) {
            direction = 1;
        } else {
            return;
        }
        List<String> labels = RegionThrottle.rungLabels();
        int next = Math.max(0, Math.min(labels.size() - 1, Math.max(0, this.rung) + direction));
        this.rung = next == 0 ? -1 : next;
        run("throttle set " + this.regionId + " " + labels.get(next));
    }

    private void run(String command) {
        Minecraft client = Minecraft.getInstance();
        if (client.player != null) {
            client.player.connection.sendCommand(
                "execute in " + this.dimension + " run wcpu " + command);
        }
    }
}

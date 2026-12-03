package org.texboobcat.wcpu.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import org.texboobcat.wcpu.network.RegionVisualizationPayload;
import org.texboobcat.wcpu.region.RegionThrottle;

import java.util.List;
import java.util.Locale;

// The popup of one region: its rate, the worker it runs on (with every worker's load) and a
// teleport. Actions are ordinary commands, so the server checks permissions and replies in chat.
final class MonitorMenu {

    static final int WIDTH = 190;
    private static final int ROW = 13;
    private static final int MAX_ROWS = 8;
    // Offsets from the top of the menu.
    private static final int RATE_TOP = 20;
    private static final int TITLE_TOP = 42;
    private static final int LIST_TOP = 54;

    private final int regionId;
    private final String dimension;
    private final boolean russian;
    private int x;
    private int y;
    private int rows = 1;
    private int entries = 1;
    private int scroll;
    // Shown at once; the next snapshot from the server confirms it.
    private int rung;
    private int worker;
    private final int runningOn;

    MonitorMenu(RegionVisualizationPayload.Cell cell, String dimension, boolean russian) {
        this.regionId = cell.regionId();
        this.dimension = dimension;
        this.russian = russian;
        this.rung = cell.forcedRung();
        this.worker = cell.pinnedWorker();
        this.runningOn = cell.workerIndex();
    }

    // Opens at the given point, kept inside the window. The first entry of the list is "auto".
    void place(int wantedX, int wantedY, int screenWidth, int screenHeight, int workers) {
        this.entries = workers + 1;
        this.rows = Math.min(this.entries, MAX_ROWS);
        this.x = Math.max(4, Math.min(screenWidth - WIDTH - 4, wantedX));
        this.y = Math.max(4, Math.min(screenHeight - height() - 4, wantedY));
    }

    private int height() {
        return LIST_TOP + this.rows * ROW + 24;
    }

    private int teleportTop() {
        return this.y + LIST_TOP + this.rows * ROW + 5;
    }

    private String tr(String english, String translated) {
        return this.russian ? translated : english;
    }

    void draw(GuiGraphics g, Font font, int mouseX, int mouseY, RegionVisualizationPayload payload) {
        g.pose().pushPose();
        g.pose().translate(0, 0, 400);
        g.fill(this.x, this.y, this.x + WIDTH, this.y + height(), MonitorStyle.PANEL);
        g.renderOutline(this.x, this.y, WIDTH, height(), MonitorStyle.ACCENT);
        g.drawString(font, tr("Region", "Регион") + " #" + this.regionId, this.x + 8, this.y + 6,
            MonitorStyle.TEXT, false);
        g.fill(this.x + 1, this.y + 17, this.x + WIDTH - 1, this.y + 18, MonitorStyle.BORDER);
        drawRate(g, font, mouseX, mouseY);
        drawWorkers(g, font, mouseX, mouseY, payload.workerLoads());
        int top = teleportTop();
        button(g, font, this.x + 6, top, WIDTH - 12, tr("Teleport there", "Телепорт туда"),
            mouseX, mouseY);
        if (this.rung >= 0 && inside(mouseX, mouseY, this.x + WIDTH - 22, this.y + RATE_TOP, 16)) {
            g.renderTooltip(font, net.minecraft.network.chat.Component.literal(
                tr("Release the rate", "Снять закрепление")), mouseX, mouseY);
        }
        g.pose().popPose();
    }

    private void drawRate(GuiGraphics g, Font font, int mouseX, int mouseY) {
        int top = this.y + RATE_TOP;
        button(g, font, this.x + 6, top, 16, "−", mouseX, mouseY);
        button(g, font, this.x + WIDTH - 40, top, 16, "+", mouseX, mouseY);
        // The release button exists only while there is something to release.
        if (this.rung >= 0) {
            button(g, font, this.x + WIDTH - 22, top, 16, "↺", mouseX, mouseY);
        }
        g.drawCenteredString(font, rateText(), this.x + (22 + WIDTH - 40) / 2, top + 3,
            this.rung < 0 ? MonitorStyle.MUTED : MonitorStyle.ACCENT);
    }

    private String rateText() {
        if (this.rung < 0) {
            return tr("Rate: auto", "Частота: авто");
        }
        String[] parts = RegionThrottle.rungLabels().get(this.rung).split("/");
        double tps = 20.0 * Integer.parseInt(parts[0]) / Integer.parseInt(parts[1]);
        return String.format(Locale.ROOT, "%s/%s · %.1f TPS", parts[0], parts[1], tps);
    }

    private void drawWorkers(GuiGraphics g, Font font, int mouseX, int mouseY, List<Float> loads) {
        g.drawString(font, tr("Worker", "Воркер"), this.x + 8, this.y + TITLE_TOP,
            MonitorStyle.MUTED, false);
        String legend = tr("busy", "занят");
        g.drawString(font, legend, this.x + WIDTH - 8 - font.width(legend), this.y + TITLE_TOP,
            MonitorStyle.MUTED, false);
        for (int row = 0; row < this.rows; row++) {
            int entry = this.scroll + row;
            int top = this.y + LIST_TOP + row * ROW;
            int index = entry - 1;
            if (inside(mouseX, mouseY, this.x + 2, top, WIDTH - 4)) {
                g.fill(this.x + 2, top, this.x + WIDTH - 2, top + ROW, MonitorStyle.HOVER);
            }
            // Radio mark: filled for the current choice.
            g.renderOutline(this.x + 8, top + 3, 7, 7, MonitorStyle.MUTED);
            if (index == this.worker) {
                g.fill(this.x + 10, top + 5, this.x + 13, top + 8, MonitorStyle.ACCENT);
            }
            String name = index < 0 ? tr("Auto", "Авто")
                : "T" + index + (index == this.runningOn ? tr("  now", "  сейчас") : "");
            g.drawString(font, name, this.x + 20, top + 3, MonitorStyle.TEXT, false);
            if (index >= 0 && index < loads.size()) {
                drawLoad(g, font, top, loads.get(index));
            }
        }
    }

    private void drawLoad(GuiGraphics g, Font font, int top, float load) {
        int left = this.x + 100, width = 52;
        g.fill(left, top + 4, left + width, top + 9, MonitorStyle.RAISED);
        // The same colour scale as regions, applied to milliseconds of a 50 ms tick.
        g.fill(left, top + 4, left + Math.round(width * load), top + 9, MonitorStyle.heat(load * 50));
        String text = Math.round(load * 100) + "%";
        g.drawString(font, text, this.x + WIDTH - 8 - font.width(text), top + 3,
            MonitorStyle.MUTED, false);
    }

    private static void button(GuiGraphics g, Font font, int left, int top, int width, String label,
                               int mouseX, int mouseY) {
        g.fill(left, top, left + width, top + 14,
            inside(mouseX, mouseY, left, top, width) ? MonitorStyle.HOVER : MonitorStyle.RAISED);
        g.drawCenteredString(font, label, left + width / 2, top + 3, MonitorStyle.TEXT);
    }

    private static boolean inside(double mouseX, double mouseY, int left, int top, int width) {
        return mouseX >= left && mouseX < left + width && mouseY >= top && mouseY < top + ROW;
    }

    void scroll(double amount) {
        this.scroll = Math.max(0, Math.min(this.entries - this.rows,
            this.scroll - (int) Math.signum(amount)));
    }

    // False when the menu should close: a click outside, or leaving by teleport.
    boolean click(double mouseX, double mouseY) {
        if (mouseX < this.x || mouseX >= this.x + WIDTH || mouseY < this.y
            || mouseY >= this.y + height()) {
            return false;
        }
        if (mouseY >= teleportTop() && mouseY < teleportTop() + 14) {
            run("region " + this.regionId + " tp");
            Minecraft.getInstance().setScreen(null);
            return false;
        }
        clickRate(mouseX, mouseY);
        clickWorker(mouseY);
        return true;
    }

    // Minus is the next slower step, plus the next faster one; above 3/4 is the automatic policy.
    private void clickRate(double mouseX, double mouseY) {
        int top = this.y + RATE_TOP;
        if (this.rung >= 0 && inside(mouseX, mouseY, this.x + WIDTH - 22, top, 16)) {
            this.rung = -1;
            run("throttle clear " + this.regionId);
        } else if (inside(mouseX, mouseY, this.x + 6, top, 16)) {
            setRate(Math.max(0, this.rung) + 1);
        } else if (inside(mouseX, mouseY, this.x + WIDTH - 40, top, 16) && this.rung >= 0) {
            setRate(this.rung - 1);
        }
    }

    private void setRate(int wanted) {
        List<String> labels = RegionThrottle.rungLabels();
        int next = Math.max(0, Math.min(labels.size() - 1, wanted));
        this.rung = next == 0 ? -1 : next;
        run("throttle set " + this.regionId + " " + labels.get(next));
    }

    private void clickWorker(double mouseY) {
        double offset = mouseY - this.y - LIST_TOP;
        if (offset < 0 || offset >= this.rows * ROW) {
            return;
        }
        int chosen = this.scroll + (int) offset / ROW - 1;
        if (chosen != this.worker) {
            this.worker = chosen;
            run("region " + this.regionId + " worker " + (chosen < 0 ? "auto" : chosen));
        }
    }

    private void run(String command) {
        Minecraft client = Minecraft.getInstance();
        if (client.player != null) {
            client.player.connection.sendCommand(
                "execute in " + this.dimension + " run wcpu " + command);
        }
    }
}

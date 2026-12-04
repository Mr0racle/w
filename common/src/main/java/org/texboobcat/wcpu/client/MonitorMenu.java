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

    static final int WIDTH = 142;
    private static final int BUTTON = 12;
    // Workers are a grid, so that many cores stay compact.
    private static final int COLUMNS = 3;
    private static final int CELL_WIDTH = 44;
    private static final int CELL_HEIGHT = 15;
    private static final int MAX_ROWS = 8;
    // Offsets from the top of the menu.
    private static final int RATE_TOP = 15;
    private static final int TITLE_TOP = 31;
    private static final int GRID_TOP = 44;

    private final int regionId;
    private final String dimension;
    private final boolean russian;
    private int x;
    private int y;
    private int rows = 1;
    private int workers;
    // First visible row of the grid.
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

    // Opens at the given point, kept inside the window.
    void place(int wantedX, int wantedY, int screenWidth, int screenHeight, int count) {
        this.workers = count;
        this.rows = Math.min(totalRows(), MAX_ROWS);
        this.x = Math.max(4, Math.min(screenWidth - WIDTH - 4, wantedX));
        this.y = Math.max(4, Math.min(screenHeight - height() - 4, wantedY));
    }

    private int totalRows() {
        return (this.workers + COLUMNS - 1) / COLUMNS;
    }

    private int height() {
        return GRID_TOP + this.rows * CELL_HEIGHT + BUTTON + 7;
    }

    private int teleportTop() {
        return this.y + GRID_TOP + this.rows * CELL_HEIGHT + 3;
    }

    private String tr(String english, String translated) {
        return this.russian ? translated : english;
    }

    void draw(GuiGraphics g, Font font, int mouseX, int mouseY, RegionVisualizationPayload payload) {
        g.pose().pushPose();
        g.pose().translate(0, 0, 400);
        g.fill(this.x, this.y, this.x + WIDTH, this.y + height(), MonitorStyle.PANEL);
        g.renderOutline(this.x, this.y, WIDTH, height(), MonitorStyle.ACCENT);
        g.drawString(font, tr("Region", "Регион") + " #" + this.regionId, this.x + 5, this.y + 4,
            MonitorStyle.TEXT, false);
        drawRate(g, font, mouseX, mouseY);
        drawWorkers(g, font, mouseX, mouseY, payload.workerLoads());
        button(g, font, this.x + 3, teleportTop(), WIDTH - 6,
            tr("Teleport there", "Телепорт туда"), mouseX, mouseY);
        if (this.rung >= 0 && inside(mouseX, mouseY, this.x + WIDTH - 17, this.y + RATE_TOP, 14)) {
            g.renderTooltip(font, net.minecraft.network.chat.Component.literal(
                tr("Release the rate", "Снять закрепление")), mouseX, mouseY);
        }
        g.pose().popPose();
    }

    private void drawRate(GuiGraphics g, Font font, int mouseX, int mouseY) {
        int top = this.y + RATE_TOP;
        button(g, font, this.x + 3, top, 14, "−", mouseX, mouseY);
        button(g, font, this.x + WIDTH - 32, top, 14, "+", mouseX, mouseY);
        // The release button exists only while there is something to release.
        if (this.rung >= 0) {
            button(g, font, this.x + WIDTH - 17, top, 14, "↺", mouseX, mouseY);
        }
        g.drawCenteredString(font, rateText(), this.x + (17 + WIDTH - 32) / 2, top + 2,
            this.rung < 0 ? MonitorStyle.MUTED : MonitorStyle.ACCENT);
    }

    private String rateText() {
        if (this.rung < 0) {
            return tr("Rate: auto", "Частота: авто");
        }
        String[] parts = RegionThrottle.rungLabels().get(this.rung).split("/");
        double tps = 20.0 * Integer.parseInt(parts[0]) / Integer.parseInt(parts[1]);
        return String.format(Locale.ROOT, "%.1f TPS", tps);
    }

    private void drawWorkers(GuiGraphics g, Font font, int mouseX, int mouseY, List<Float> loads) {
        g.drawString(font, tr("Worker", "Воркер"), this.x + 5, this.y + TITLE_TOP + 2,
            MonitorStyle.MUTED, false);
        int autoLeft = this.x + WIDTH - 37;
        button(g, font, autoLeft, this.y + TITLE_TOP, 34, tr("Auto", "Авто"), mouseX, mouseY);
        if (this.worker < 0) {
            g.renderOutline(autoLeft, this.y + TITLE_TOP, 34, BUTTON, MonitorStyle.ACCENT);
        }
        int first = this.scroll * COLUMNS;
        for (int i = first; i < Math.min(this.workers, first + this.rows * COLUMNS); i++) {
            int left = this.x + 3 + (i - first) % COLUMNS * (CELL_WIDTH + 2);
            int top = this.y + GRID_TOP + (i - first) / COLUMNS * CELL_HEIGHT;
            drawCell(g, font, i, left, top, i < loads.size() ? loads.get(i) : 0,
                inside(mouseX, mouseY, left, top, CELL_WIDTH));
        }
    }

    // Number and load; an outline marks the choice, a blue number where the region runs now.
    private void drawCell(GuiGraphics g, Font font, int index, int left, int top, float load,
                          boolean hover) {
        g.fill(left, top, left + CELL_WIDTH, top + CELL_HEIGHT - 1,
            hover ? MonitorStyle.HOVER : MonitorStyle.RAISED);
        g.drawString(font, "T" + index, left + 3, top + 2,
            index == this.runningOn ? MonitorStyle.ACCENT : MonitorStyle.TEXT, false);
        String text = Math.round(load * 100) + "%";
        g.drawString(font, text, left + CELL_WIDTH - 3 - font.width(text), top + 2,
            MonitorStyle.MUTED, false);
        // The same colour scale as regions, applied to milliseconds of a 50 ms tick.
        g.fill(left + 2, top + 11, left + 2 + Math.round((CELL_WIDTH - 4) * load), top + 13,
            MonitorStyle.heat(load * 50));
        if (index == this.worker) {
            g.renderOutline(left, top, CELL_WIDTH, CELL_HEIGHT - 1, MonitorStyle.ACCENT);
        }
    }

    private static void button(GuiGraphics g, Font font, int left, int top, int width, String label,
                               int mouseX, int mouseY) {
        g.fill(left, top, left + width, top + BUTTON,
            inside(mouseX, mouseY, left, top, width) ? MonitorStyle.HOVER : MonitorStyle.RAISED);
        g.drawCenteredString(font, label, left + width / 2, top + 2, MonitorStyle.TEXT);
    }

    private static boolean inside(double mouseX, double mouseY, int left, int top, int width) {
        return mouseX >= left && mouseX < left + width && mouseY >= top && mouseY < top + BUTTON;
    }

    void scroll(double amount) {
        this.scroll = Math.max(0, Math.min(totalRows() - this.rows,
            this.scroll - (int) Math.signum(amount)));
    }

    // False when the menu should close: a click outside, or leaving by teleport.
    boolean click(double mouseX, double mouseY) {
        if (mouseX < this.x || mouseX >= this.x + WIDTH || mouseY < this.y
            || mouseY >= this.y + height()) {
            return false;
        }
        if (mouseY >= teleportTop() && mouseY < teleportTop() + BUTTON) {
            run("region " + this.regionId + " tp");
            Minecraft.getInstance().setScreen(null);
            return false;
        }
        clickRate(mouseX, mouseY);
        clickWorker(mouseX, mouseY);
        return true;
    }

    // Minus is the next slower step, plus the next faster one. Only the release button returns to auto.
    private void clickRate(double mouseX, double mouseY) {
        int top = this.y + RATE_TOP;
        if (this.rung >= 0 && inside(mouseX, mouseY, this.x + WIDTH - 17, top, 14)) {
            this.rung = -1;
            run("throttle clear " + this.regionId);
        } else if (inside(mouseX, mouseY, this.x + 3, top, 14)) {
            setRate(Math.max(0, this.rung) + 1);
        } else if (inside(mouseX, mouseY, this.x + WIDTH - 32, top, 14)) {
            // From auto this pins full speed.
            setRate(this.rung - 1);
        }
    }

    private void setRate(int wanted) {
        List<String> labels = RegionThrottle.rungLabels();
        int next = Math.max(0, Math.min(labels.size() - 1, wanted));
        this.rung = next;
        run("throttle set " + this.regionId + " " + labels.get(next));
    }

    private void clickWorker(double mouseX, double mouseY) {
        if (inside(mouseX, mouseY, this.x + WIDTH - 37, this.y + TITLE_TOP, 34)) {
            choose(-1);
            return;
        }
        double across = mouseX - this.x - 3, down = mouseY - this.y - GRID_TOP;
        if (across < 0 || down < 0 || down >= this.rows * CELL_HEIGHT) {
            return;
        }
        int column = (int) across / (CELL_WIDTH + 2);
        int index = (this.scroll + (int) down / CELL_HEIGHT) * COLUMNS + column;
        if (column < COLUMNS && index < this.workers) {
            choose(index);
        }
    }

    private void choose(int chosen) {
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

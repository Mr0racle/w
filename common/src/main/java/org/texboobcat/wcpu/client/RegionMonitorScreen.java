package org.texboobcat.wcpu.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.texboobcat.wcpu.network.RegionVisualizationPayload;
import org.texboobcat.wcpu.region.RegionSectionPos;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

/** Full-screen, client-only view of the last server-published region snapshot. */
public final class RegionMonitorScreen extends Screen {

    private static final int SIDEBAR_WIDTH = 196;
    private static final int BACKGROUND = 0xFF11151B;
    private static final int PANEL = 0xE0192029;
    private static final int BORDER = 0xFF35404D;
    private static final int TEXT = 0xFFE5EAF0;
    private static final int MUTED = 0xFF9AA6B4;
    // Pixels per section. The camera never fits all sections at once: Sable plots lie about
    // 20 million blocks away, so such a fit would shrink every section below one pixel.
    private static final double DEFAULT_CELL = 16.0;
    private static final double MIN_CELL = 2.0;
    private static final double MAX_CELL = 96.0;
    private static final int PLOT_BLOCK_THRESHOLD = 10_000_000;
    private static final int LIST_ROW = 14;

    private RegionVisualizationPayload payload;
    private final Map<Long, Integer> ownerBySection = new HashMap<>();
    private int selectedRegion = -1;
    private double cell = DEFAULT_CELL;
    // Camera center in section coordinates; double keeps precision at plot distances.
    private double centerX;
    private double centerZ;
    private int listScroll;
    private double dragX;
    private double dragY;
    private boolean dragging;
    private boolean centered;

    public RegionMonitorScreen(RegionVisualizationPayload payload) {
        super(Component.empty());
        this.payload = payload;
        rebuildOwners();
        this.selectedRegion = payload.currentRegionId();
    }

    public void accept(RegionVisualizationPayload next) {
        this.payload = next;
        rebuildOwners();
        if (this.selectedRegion < 0 && next.currentRegionId() >= 0) {
            this.selectedRegion = next.currentRegionId();
        }
    }

    private boolean russian() {
        return "ru".equals(this.payload.language());
    }

    private String tr(String english, String russian) {
        return russian() ? russian : english;
    }

    @Override
    protected void init() {
        super.init();
        // init() also runs on window resize, which must not move the camera.
        if (!this.centered) {
            centerOnPlayer();
            this.centered = true;
        }
    }

    private void centerOnPlayer() {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) {
            return;
        }
        double sectionBlocks = 16 << this.payload.sectionShift();
        this.centerX = client.player.getX() / sectionBlocks;
        this.centerZ = client.player.getZ() / sectionBlocks;
        this.selectedRegion = this.payload.currentRegionId();
    }

    // Centers on the region's section closest to its middle, so the view never lands in a gap.
    private void centerOnRegion(int regionId) {
        double sumX = 0, sumZ = 0;
        int count = 0;
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            if (c.regionId() != regionId) continue;
            sumX += RegionSectionPos.x(c.section());
            sumZ += RegionSectionPos.z(c.section());
            count++;
        }
        if (count == 0) {
            return;
        }
        double meanX = sumX / count, meanZ = sumZ / count;
        double best = Double.MAX_VALUE;
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            if (c.regionId() != regionId) continue;
            int x = RegionSectionPos.x(c.section()), z = RegionSectionPos.z(c.section());
            double distance = (x - meanX) * (x - meanX) + (z - meanZ) * (z - meanZ);
            if (distance < best) {
                best = distance;
                this.centerX = x + 0.5;
                this.centerZ = z + 0.5;
            }
        }
        this.selectedRegion = regionId;
    }

    private boolean isPlot(long section) {
        long sectionBlocks = 16L << this.payload.sectionShift();
        return Math.abs(RegionSectionPos.x(section) * sectionBlocks) >= PLOT_BLOCK_THRESHOLD
            || Math.abs(RegionSectionPos.z(section) * sectionBlocks) >= PLOT_BLOCK_THRESHOLD;
    }

    private int mapRight() {
        return this.width - SIDEBAR_WIDTH - 18;
    }

    private double screenX(double sectionX) {
        return (12 + mapRight()) * 0.5 + (sectionX - this.centerX) * this.cell;
    }

    private double screenY(double sectionZ) {
        return this.height * 0.5 + (sectionZ - this.centerZ) * this.cell;
    }

    private double sectionAtX(double mouseX) {
        return this.centerX + (mouseX - (12 + mapRight()) * 0.5) / this.cell;
    }

    private double sectionAtZ(double mouseY) {
        return this.centerZ + (mouseY - this.height * 0.5) / this.cell;
    }

    // Zooms so that the point under (mouseX, mouseY) stays where it is.
    private void zoom(double factor, double mouseX, double mouseY) {
        double x = sectionAtX(mouseX), z = sectionAtZ(mouseY);
        double next = Math.max(MIN_CELL, Math.min(MAX_CELL, this.cell * factor));
        this.centerX = x + (this.centerX - x) * this.cell / next;
        this.centerZ = z + (this.centerZ - z) * this.cell / next;
        this.cell = next;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, this.height, BACKGROUND);
        int mapRight = this.width - SIDEBAR_WIDTH - 18;
        int mapTop = 34;
        int mapBottom = this.height - 34;
        int mapLeft = 12;

        graphics.fill(mapLeft, 8, this.width - 8, 28, PANEL);
        graphics.fill(mapLeft, mapTop, mapRight, mapBottom, 0xFF0B0F14);
        graphics.renderOutline(mapLeft, mapTop, mapRight - mapLeft, mapBottom - mapTop, BORDER);
        graphics.fill(mapRight + 8, mapTop, this.width - 8, mapBottom, PANEL);
        graphics.renderOutline(mapRight + 8, mapTop, this.width - mapRight - 16,
            mapBottom - mapTop, BORDER);

        graphics.drawString(this.font, tr("Regions", "Регионы"), 18, 14, TEXT, false);
        graphics.drawString(this.font, tr("Zoom", "Масштаб") + ": "
            + String.format(java.util.Locale.ROOT, "%.1fx", this.cell / DEFAULT_CELL),
            this.width - 226, 14, MUTED, false);
        drawTopButton(graphics, this.width - 112, 10, "+");
        drawTopButton(graphics, this.width - 88, 10, "−");
        drawTopButton(graphics, this.width - 64, 10, "◎");
        drawMap(graphics, mapLeft + 1, mapTop + 1, mapRight - mapLeft - 2,
            mapBottom - mapTop - 2);
        drawSidebar(graphics, mapRight + 16, mapTop + 10, this.width - mapRight - 32);
        graphics.drawString(this.font,
            tr("Wheel: zoom  |  Drag: move  |  Click list: go to region  |  Esc: close",
                "Колесо: масштаб  |  Тянуть: движение  |  Клик по списку: к региону  |  Esc: закрыть"),
            16, this.height - 20, MUTED, false);
        // Do not call Screen.render() here: its default implementation applies menu blur.
    }

    private void drawMap(GuiGraphics g, int left, int top, int width, int height) {
        if (this.payload.cells().isEmpty()) {
            g.drawCenteredString(this.font, tr("No active region sections were sent by the server",
                "Сервер не передал активные секции регионов"),
                left + width / 2, top + height / 2, 0xFFFFB45C);
            return;
        }
        g.enableScissor(left, top, left + width, top + height);
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            drawMapCell(g, c, left, top, left + width, top + height);
        }
        drawPlayer(g);
        g.disableScissor();
    }

    private void drawMapCell(GuiGraphics g, RegionVisualizationPayload.Cell c,
                             int left, int top, int right, int bottom) {
        int sx = RegionSectionPos.x(c.section());
        int sz = RegionSectionPos.z(c.section());
        double fx = screenX(sx), fy = screenY(sz);
        if (fx + this.cell < left || fx > right || fy + this.cell < top || fy > bottom) {
            return;
        }
        int x = (int) Math.floor(fx);
        int y = (int) Math.floor(fy);
        int size = Math.max(1, (int) Math.floor(screenX(sx + 1)) - x);
        g.fill(x, y, x + size, y + size, heat(c.tickMillis()));
        if (c.regionId() == this.selectedRegion) {
            g.renderOutline(x, y, size, size, 0xFFFFFFFF);
        }
        if (size >= 4) {
            drawRegionEdges(g, sx, sz, c.regionId(), x, y, size);
        }
        String id = Integer.toString(c.regionId());
        if (size >= this.font.width(id) + 4) {
            g.drawCenteredString(this.font, id, x + size / 2, y + size / 2 - 4, 0xFFFFFFFF);
        }
    }

    private void drawPlayer(GuiGraphics g) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) {
            return;
        }
        double sectionBlocks = 16 << this.payload.sectionShift();
        int x = (int) Math.floor(screenX(client.player.getX() / sectionBlocks));
        int y = (int) Math.floor(screenY(client.player.getZ() / sectionBlocks));
        g.fill(x - 3, y - 3, x + 3, y + 3, 0xFF000000);
        g.fill(x - 2, y - 2, x + 2, y + 2, 0xFFFFFFFF);
    }

    private void drawRegionEdges(GuiGraphics g, int sx, int sz, int regionId,
                                 int x, int y, int size) {
        if (!same(sx - 1, sz, regionId)) {
            g.fill(x, y, x + 1, y + size, 0xFF080B0F);
        }
        if (!same(sx + 1, sz, regionId)) {
            g.fill(x + size - 1, y, x + size, y + size, 0xFF080B0F);
        }
        if (!same(sx, sz - 1, regionId)) {
            g.fill(x, y, x + size, y + 1, 0xFF080B0F);
        }
        if (!same(sx, sz + 1, regionId)) {
            g.fill(x, y + size - 1, x + size, y + size, 0xFF080B0F);
        }
    }

    private void drawSidebar(GuiGraphics g, int x, int y, int width) {
        Map<Integer, RegionVisualizationPayload.Cell> regions = regionCells();
        g.drawString(this.font, tr("Selected region", "Выбранный регион"), x, y, MUTED, false);
        RegionVisualizationPayload.Cell selected = regions.get(this.selectedRegion);
        if (selected == null) {
            g.drawString(this.font, tr("Select a region on the map", "Выберите регион на карте"),
                x, y + 18, TEXT, false);
        } else {
            int yy = y + 22;
            g.drawString(this.font, "#" + selected.regionId(), x, yy, TEXT, true);
            yy += 20;
            line(g, x, yy, tr("Tick time", "Время тика"),
                String.format(java.util.Locale.ROOT, "%.2f ms", selected.tickMillis()));
            yy += 17;
            line(g, x, yy, tr("Worker", "Поток"),
                selected.workerIndex() < 0 ? "—" : "T" + selected.workerIndex());
            yy += 17;
            line(g, x, yy, tr("Tick rate", "Частота тиков"),
                selected.tickDivisor() <= 1 ? "20 TPS" : "20 / " + selected.tickDivisor());
            yy += 17;
            line(g, x, yy, tr("Sections", "Секции"), Integer.toString(sectionCount(selected.regionId())));
        }
        int yy = y + 122;
        g.fill(x, yy, x + width, yy + 1, BORDER);
        yy += 10;
        g.drawString(this.font, tr("All regions", "Все регионы") + " (" + regions.size() + ")",
            x, yy, MUTED, false);
        yy += 18;
        List<RegionVisualizationPayload.Cell> ordered = orderedRegions();
        this.listScroll = Math.max(0, Math.min(this.listScroll, ordered.size() - listRows()));
        for (int i = this.listScroll; i < ordered.size() && i < this.listScroll + listRows(); i++) {
            RegionVisualizationPayload.Cell c = ordered.get(i);
            g.fill(x, yy + 2, x + 7, yy + 9, heat(c.tickMillis()));
            String label = "#" + c.regionId() + "  "
                + String.format(java.util.Locale.ROOT, "%.1f ms", c.tickMillis())
                + (c.regionId() == this.payload.currentRegionId() ? tr("  you", "  вы") : "")
                + (isPlot(c.section()) ? "  Sable" : "");
            g.drawString(this.font, label, x + 12, yy, c.regionId() == this.selectedRegion
                ? 0xFFFFFFFF : MUTED, false);
            yy += LIST_ROW;
        }
        int bottom = this.height - 42;
        g.drawString(this.font, tr("Updated every 2.5 seconds", "Обновление каждые 2,5 секунды"),
            x, bottom, MUTED, false);
        g.drawString(this.font, tr("Parallel regions", "Параллельных регионов")
            + ": " + this.payload.parallelRegions(), x, bottom + 13, MUTED, false);
    }

    private List<RegionVisualizationPayload.Cell> orderedRegions() {
        return regionCells().values().stream()
            .sorted(Comparator.comparingDouble(RegionVisualizationPayload.Cell::tickMillis).reversed())
            .toList();
    }

    // The list starts below the selected-region block and ends above the footer text.
    private int listTop() {
        return 34 + 10 + 122 + 10 + 18;
    }

    private int listRows() {
        return Math.max(0, (this.height - 46 - listTop()) / LIST_ROW);
    }

    private void drawTopButton(GuiGraphics g, int x, int y, String label) {
        g.fill(x, y, x + 20, y + 16, 0xFF293440);
        g.renderOutline(x, y, 20, 16, BORDER);
        g.drawCenteredString(this.font, label, x + 10, y + 4, TEXT);
    }

    private void line(GuiGraphics g, int x, int y, String label, String value) {
        g.drawString(this.font, label, x, y, MUTED, false);
        g.drawString(this.font, value, x + 78, y, TEXT, false);
    }

    private Map<Integer, RegionVisualizationPayload.Cell> regionCells() {
        Map<Integer, RegionVisualizationPayload.Cell> result = new LinkedHashMap<>();
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            RegionVisualizationPayload.Cell previous = result.get(c.regionId());
            if (previous == null || c.tickMillis() > previous.tickMillis()) {
                result.put(c.regionId(), c);
            }
        }
        return result;
    }

    private int sectionCount(int regionId) {
        int count = 0;
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            if (c.regionId() == regionId) count++;
        }
        return count;
    }

    private void rebuildOwners() {
        this.ownerBySection.clear();
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            this.ownerBySection.put(c.section(), c.regionId());
        }
    }

    private boolean same(int x, int z, int regionId) {
        Integer owner = this.ownerBySection.get(RegionSectionPos.pack(x, z));
        return owner != null && owner == regionId;
    }

    private static int heat(float millis) {
        if (millis < 2.0F) return 0xFF35C98A;
        if (millis < 5.0F) return 0xFF9CCC45;
        if (millis < 10.0F) return 0xFFFFC247;
        if (millis < 20.0F) return 0xFFFF873D;
        return 0xFFFF4D5A;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (isInsideMap(mouseX, mouseY)) {
            selectRegionAt(mouseX, mouseY);
            beginMapDrag(mouseX, mouseY);
            return true;
        }
        if (handleZoomButton(mouseX, mouseY) || handleListClick(mouseX, mouseY)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private boolean handleListClick(double mouseX, double mouseY) {
        if (mouseX < mapRight() + 8 || mouseY < listTop()) {
            return false;
        }
        int row = (int) (mouseY - listTop()) / LIST_ROW;
        List<RegionVisualizationPayload.Cell> ordered = orderedRegions();
        int index = this.listScroll + row;
        if (row >= listRows() || index >= ordered.size()) {
            return false;
        }
        centerOnRegion(ordered.get(index).regionId());
        return true;
    }

    private boolean isInsideMap(double mouseX, double mouseY) {
        int right = this.width - SIDEBAR_WIDTH - 18;
        return mouseX >= 12 && mouseX < right && mouseY >= 34 && mouseY < this.height - 34;
    }

    private void selectRegionAt(double mouseX, double mouseY) {
        long section = RegionSectionPos.pack((int) Math.floor(sectionAtX(mouseX)),
            (int) Math.floor(sectionAtZ(mouseY)));
        Integer owner = this.ownerBySection.get(section);
        if (owner != null) {
            this.selectedRegion = owner;
        }
    }

    private void beginMapDrag(double mouseX, double mouseY) {
        this.dragging = true;
        this.dragX = mouseX;
        this.dragY = mouseY;
    }

    private boolean handleZoomButton(double mouseX, double mouseY) {
        if (mouseY < 8 || mouseY > 28) {
            return false;
        }
        double middleX = (12 + mapRight()) * 0.5, middleY = this.height * 0.5;
        if (mouseX > this.width - 112 && mouseX < this.width - 92) {
            zoom(1.25, middleX, middleY);
            return true;
        }
        if (mouseX > this.width - 88 && mouseX < this.width - 68) {
            zoom(1.0 / 1.25, middleX, middleY);
            return true;
        }
        if (mouseX > this.width - 64 && mouseX < this.width - 44) {
            this.cell = DEFAULT_CELL;
            centerOnPlayer();
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button,
                                double dragX, double dragY) {
        if (this.dragging && button == 0) {
            this.centerX -= (mouseX - this.dragX) / this.cell;
            this.centerZ -= (mouseY - this.dragY) / this.cell;
            this.dragX = mouseX;
            this.dragY = mouseY;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0 && this.dragging) {
            this.dragging = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0) {
            if (isInsideMap(mouseX, mouseY)) {
                zoom(scrollY > 0 ? 1.15 : 1.0 / 1.15, mouseX, mouseY);
            } else {
                this.listScroll -= (int) Math.signum(scrollY);
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(null);
    }
}

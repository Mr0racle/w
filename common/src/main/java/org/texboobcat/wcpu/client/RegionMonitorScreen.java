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
    private static final double MIN_ZOOM = 0.25;
    private static final double MAX_ZOOM = 128.0;

    private RegionVisualizationPayload payload;
    private final Map<Long, Integer> ownerBySection = new HashMap<>();
    private int selectedRegion = -1;
    private double zoom = 1.0;
    private double panX;
    private double panY;
    private double dragX;
    private double dragY;
    private boolean dragging;
    private boolean initializedView;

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
        this.initializedView = false;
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
            + String.format(java.util.Locale.ROOT, "%.1fx", this.zoom),
            this.width - 226, 14, MUTED, false);
        drawTopButton(graphics, this.width - 112, 10, "+");
        drawTopButton(graphics, this.width - 88, 10, "−");
        drawTopButton(graphics, this.width - 64, 10, "↺");
        drawMap(graphics, mapLeft + 1, mapTop + 1, mapRight - mapLeft - 2,
            mapBottom - mapTop - 2);
        drawSidebar(graphics, mapRight + 16, mapTop + 10, this.width - mapRight - 32);
        graphics.drawString(this.font,
            tr("Wheel: zoom  |  Drag: move  |  Esc: close",
                "Колесо: масштаб  |  Перетаскивание: движение  |  Esc: закрыть"),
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
        Bounds b = bounds();
        MapView view = mapView(left, top, width, height, b);
        initializeMapView();
        view = new MapView(view.originX() + this.panX, view.originY() + this.panY,
            view.cell(), view.bounds());
        g.enableScissor(left, top, left + width, top + height);
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            drawMapCell(g, c, view);
        }
        g.disableScissor();
    }

    private MapView mapView(int left, int top, int width, int height, Bounds bounds) {
        double extentX = bounds.maxX - bounds.minX + 1.0;
        double extentZ = bounds.maxZ - bounds.minZ + 1.0;
        double fit = Math.min((width - 24.0) / extentX, (height - 24.0) / extentZ);
        // Fit the complete section bounds, even when distant active regions are far apart.
        // Clamping this to 1 px can make the virtual map larger than the viewport and hide
        // every cluster away from the empty center between them.
        double cell = Math.min(28.0, fit) * this.zoom;
        double originX = left + (width - extentX * cell) * 0.5;
        double originY = top + (height - extentZ * cell) * 0.5;
        return new MapView(originX, originY, cell, bounds);
    }

    private void initializeMapView() {
        if (this.initializedView) {
            return;
        }
        this.panX = 0;
        this.panY = 0;
        this.initializedView = true;
    }

    private void drawMapCell(GuiGraphics g, RegionVisualizationPayload.Cell c, MapView view) {
        int sx = RegionSectionPos.x(c.section());
        int sz = RegionSectionPos.z(c.section());
        int x = (int) Math.floor(view.originX() + (sx - view.bounds().minX) * view.cell());
        int y = (int) Math.floor(view.originY() + (sz - view.bounds().minZ) * view.cell());
        int size = Math.max(1, (int) Math.ceil(view.cell()));
        g.fill(x, y, x + size, y + size, heat(c.tickMillis()));
        if (c.regionId() == this.selectedRegion) {
            g.renderOutline(x, y, size, size, 0xFFFFFFFF);
        }
        // At distant zoom levels a section can occupy only 1-2 pixels.
        // Drawing all four borders would cover the entire heat cell with the dark boundary color.
        // Keep the heat map visible at that scale; draw crisp region borders when zoomed in.
        if (size >= 4) {
            drawRegionEdges(g, sx, sz, c.regionId(), x, y, size);
        }
        if (view.cell() >= 13) {
            g.drawCenteredString(this.font, Integer.toString(c.regionId()), x + size / 2,
                y + size / 2 - 4, 0xFFFFFFFF);
        }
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
        List<RegionVisualizationPayload.Cell> ordered = regions.values().stream()
            .sorted(Comparator.comparingDouble(RegionVisualizationPayload.Cell::tickMillis).reversed())
            .toList();
        for (RegionVisualizationPayload.Cell c : ordered) {
            if (yy > this.height - 48) {
                break;
            }
            int swatch = heat(c.tickMillis());
            g.fill(x, yy + 2, x + 7, yy + 9, swatch);
            String label = "#" + c.regionId() + "  "
                + String.format(java.util.Locale.ROOT, "%.1f ms", c.tickMillis());
            g.drawString(this.font, label, x + 12, yy, c.regionId() == this.selectedRegion
                ? 0xFFFFFFFF : TEXT, false);
            yy += 14;
        }
        int bottom = this.height - 42;
        g.drawString(this.font, tr("Updated every 2.5 seconds", "Обновление каждые 2,5 секунды"),
            x, bottom, MUTED, false);
        g.drawString(this.font, tr("Parallel regions", "Параллельных регионов")
            + ": " + this.payload.parallelRegions(), x, bottom + 13, MUTED, false);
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

    private Bounds bounds() {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            int x = RegionSectionPos.x(c.section()), z = RegionSectionPos.z(c.section());
            minX = Math.min(minX, x); maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
        }
        return new Bounds(minX, minZ, maxX, maxZ);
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
        if (handleZoomButton(mouseX, mouseY)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private boolean isInsideMap(double mouseX, double mouseY) {
        int right = this.width - SIDEBAR_WIDTH - 18;
        return mouseX >= 12 && mouseX < right && mouseY >= 34 && mouseY < this.height - 34;
    }

    private void selectRegionAt(double mouseX, double mouseY) {
        if (this.payload.cells().isEmpty()) {
            return;
        }
        int mapWidth = this.width - SIDEBAR_WIDTH - 18 - 12 - 2;
        int mapHeight = this.height - 34 - 34 - 2;
        MapView view = mapView(13, 35, mapWidth, mapHeight, bounds());
        view = new MapView(view.originX() + this.panX, view.originY() + this.panY,
            view.cell(), view.bounds());
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            if (isCellAt(c, mouseX, mouseY, view)) {
                this.selectedRegion = c.regionId();
                return;
            }
        }
    }

    private boolean isCellAt(RegionVisualizationPayload.Cell c, double mouseX, double mouseY,
                             MapView view) {
        int x = (int) Math.floor(view.originX()
            + (RegionSectionPos.x(c.section()) - view.bounds().minX) * view.cell());
        int y = (int) Math.floor(view.originY()
            + (RegionSectionPos.z(c.section()) - view.bounds().minZ) * view.cell());
        double size = Math.max(1, view.cell());
        return mouseX >= x && mouseX < x + size && mouseY >= y && mouseY < y + size;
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
        if (mouseX > this.width - 112 && mouseX < this.width - 92) {
            this.zoom = Math.min(MAX_ZOOM, this.zoom * 1.25);
            return true;
        }
        if (mouseX > this.width - 88 && mouseX < this.width - 68) {
            this.zoom = Math.max(MIN_ZOOM, this.zoom / 1.25);
            return true;
        }
        if (mouseX > this.width - 64 && mouseX < this.width - 44) {
            this.zoom = 1.0;
            this.panX = 0;
            this.panY = 0;
            this.initializedView = false;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button,
                                double dragX, double dragY) {
        if (this.dragging && button == 0) {
            this.panX += mouseX - this.dragX;
            this.panY += mouseY - this.dragY;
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
            double next = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, this.zoom * (scrollY > 0 ? 1.15 : 1.0 / 1.15)));
            this.zoom = next;
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(null);
    }

    private record Bounds(int minX, int minZ, int maxX, int maxZ) {
    }

    private record MapView(double originX, double originY, double cell, Bounds bounds) {
    }
}

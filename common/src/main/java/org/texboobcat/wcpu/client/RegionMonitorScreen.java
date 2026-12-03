package org.texboobcat.wcpu.client;

import dev.architectury.networking.NetworkManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.material.MapColor;
import org.texboobcat.wcpu.network.MapTilesPayload;
import org.texboobcat.wcpu.network.MonitorRequestPayload;
import org.texboobcat.wcpu.network.RegionVisualizationPayload;
import org.texboobcat.wcpu.region.RegionSectionPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

/** Full-screen, client-only view of the last server-published region snapshot. */
public final class RegionMonitorScreen extends Screen {

    private static final int SIDEBAR_WIDTH = 196;
    private static final int BACKGROUND = 0xFF11151B;
    private static final int PANEL = 0xE0192029;
    private static final int BUTTON = 0xFF293440;
    private static final int BUTTON_ACTIVE = 0xFF45607A;
    private static final int BORDER = 0xFF35404D;
    private static final int TEXT = 0xFFE5EAF0;
    private static final int MUTED = 0xFF9AA6B4;
    // Pixels per section. The camera never fits all sections at once.
    private static final double DEFAULT_CELL = 32.0;
    private static final double MIN_CELL = 4.0;
    private static final double MAX_CELL = 256.0;
    private static final int LIST_ROW = 14;
    private static final int MAP_TOP = 34;
    private static final int LIST_TOP = 174;
    // Client ticks before an old tile is requested again, and before a lost request is retried.
    private static final long TILE_REFRESH = 200;
    private static final long TILE_RETRY = 40;

    private RegionVisualizationPayload payload;
    private final Map<Long, Integer> ownerBySection = new HashMap<>();
    private final Map<Long, Tile> tiles = new HashMap<>();
    private final Map<Long, Long> requested = new HashMap<>();
    private final String homeDimension;
    // The tab and dimension asked for; the payload catches up one round trip later.
    private String dimension;
    private boolean plots;
    private boolean pendingCenter;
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
    private long ticks;

    public RegionMonitorScreen(RegionVisualizationPayload payload) {
        super(Component.empty());
        this.payload = payload;
        this.homeDimension = payload.dimension();
        this.dimension = payload.dimension();
        this.plots = payload.plots();
        rebuildOwners();
        this.selectedRegion = payload.currentRegionId();
    }

    public void accept(RegionVisualizationPayload next) {
        if (!next.dimension().equals(this.dimension) || next.plots() != this.plots) {
            return;
        }
        this.payload = next;
        rebuildOwners();
        if (this.pendingCenter) {
            this.pendingCenter = false;
            centerView();
        }
    }

    public void accept(MapTilesPayload next) {
        if (!next.dimension().equals(this.dimension)) {
            return;
        }
        for (MapTilesPayload.Tile tile : next.tiles()) {
            if (tile.colors().length != MapTilesPayload.SIDE * MapTilesPayload.SIDE * 2) {
                continue;
            }
            this.tiles.put(tile.chunk(), new Tile(colors(tile.colors()), this.ticks));
        }
    }

    private static int[] colors(byte[] data) {
        int[] result = new int[data.length / 2];
        for (int i = 0; i < result.length; i++) {
            int rgb = MapColor.byId(data[i * 2] & 0x3F).col;
            int shade = data[i * 2 + 1] == 0 ? 180 : data[i * 2 + 1] == 2 ? 255 : 220;
            result[i] = rgb == 0 ? 0 : 0xFF000000
                | ((rgb >> 16 & 255) * shade / 255) << 16
                | ((rgb >> 8 & 255) * shade / 255) << 8
                | (rgb & 255) * shade / 255;
        }
        return result;
    }

    private String tr(String english, String russian) {
        return "ru".equals(this.payload.language()) ? russian : english;
    }

    @Override
    protected void init() {
        super.init();
        // init() also runs on window resize, which must not move the camera.
        if (!this.centered) {
            centerView();
            this.centered = true;
        }
    }

    private boolean showsPlayer() {
        return !this.plots && this.dimension.equals(this.homeDimension);
    }

    // On the player where they are visible, otherwise on the heaviest region.
    private void centerView() {
        Minecraft client = Minecraft.getInstance();
        if (showsPlayer() && client.player != null) {
            double sectionBlocks = 16 << this.payload.sectionShift();
            this.centerX = client.player.getX() / sectionBlocks;
            this.centerZ = client.player.getZ() / sectionBlocks;
            this.selectedRegion = this.payload.currentRegionId();
            return;
        }
        List<RegionVisualizationPayload.Cell> ordered = orderedRegions();
        if (!ordered.isEmpty()) {
            centerOnRegion(ordered.get(0).regionId());
        }
    }

    // Centers on the region's section closest to its middle, so the view never lands in a gap.
    private void centerOnRegion(int regionId) {
        RegionVisualizationPayload.Cell middle = middleCell(regionId);
        if (middle != null) {
            this.centerX = RegionSectionPos.x(middle.section()) + 0.5;
            this.centerZ = RegionSectionPos.z(middle.section()) + 0.5;
            this.selectedRegion = regionId;
        }
    }

    private RegionVisualizationPayload.Cell middleCell(int regionId) {
        double sumX = 0, sumZ = 0;
        int count = 0;
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            if (c.regionId() != regionId) continue;
            sumX += RegionSectionPos.x(c.section());
            sumZ += RegionSectionPos.z(c.section());
            count++;
        }
        RegionVisualizationPayload.Cell result = null;
        double best = Double.MAX_VALUE;
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            if (c.regionId() != regionId) continue;
            double dx = RegionSectionPos.x(c.section()) - sumX / count;
            double dz = RegionSectionPos.z(c.section()) - sumZ / count;
            if (dx * dx + dz * dz < best) {
                best = dx * dx + dz * dz;
                result = c;
            }
        }
        return result;
    }

    private void switchView(String nextDimension, boolean nextPlots) {
        if (nextDimension.equals(this.dimension) && nextPlots == this.plots) {
            return;
        }
        if (!nextDimension.equals(this.dimension)) {
            this.tiles.clear();
            this.requested.clear();
        }
        this.dimension = nextDimension;
        this.plots = nextPlots;
        this.pendingCenter = true;
        this.selectedRegion = -1;
        this.listScroll = 0;
        // Show an empty map until the new snapshot arrives.
        this.payload = new RegionVisualizationPayload(true, this.payload.sectionShift(), -1, 0,
            0, 0, this.payload.language(), true, false, nextDimension, nextPlots,
            this.payload.dimensions(), List.of());
        rebuildOwners();
        request(new long[0]);
    }

    private void request(long[] chunks) {
        NetworkManager.sendToServer(
            new MonitorRequestPayload(false, this.dimension, this.plots, chunks));
    }

    @Override
    public void tick() {
        this.ticks++;
        if (this.ticks % 5 != 0) {
            return;
        }
        long[] wanted = wantedChunks();
        if (wanted.length > 0 || this.pendingCenter) {
            request(wanted);
        }
    }

    // Missing or old map chunks of visible sections, nearest to the middle of the view first.
    private long[] wantedChunks() {
        List<RegionVisualizationPayload.Cell> visible = this.payload.cells().stream()
            .filter(c -> isVisible(c.section()))
            .sorted(Comparator.comparingDouble(c ->
                Math.hypot(RegionSectionPos.x(c.section()) + 0.5 - this.centerX,
                    RegionSectionPos.z(c.section()) + 0.5 - this.centerZ)))
            .toList();
        return visible.stream()
            .flatMapToLong(c -> chunksOf(c.section()))
            .filter(this::needsTile)
            .limit(MonitorRequestPayload.MAX_CHUNKS)
            .peek(chunk -> this.requested.put(chunk, this.ticks))
            .toArray();
    }

    private LongStream chunksOf(long section) {
        int side = 1 << this.payload.sectionShift();
        return IntStream.range(0, side * side).mapToLong(i -> ChunkPos.asLong(
            RegionSectionPos.x(section) * side + i % side,
            RegionSectionPos.z(section) * side + i / side));
    }

    private boolean needsTile(long chunk) {
        Tile tile = this.tiles.get(chunk);
        if (tile != null && this.ticks - tile.received() <= TILE_REFRESH) {
            return false;
        }
        Long asked = this.requested.get(chunk);
        return asked == null || this.ticks - asked > TILE_RETRY;
    }

    @Override
    public void removed() {
        NetworkManager.sendToServer(
            new MonitorRequestPayload(true, this.dimension, this.plots, new long[0]));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private int mapRight() {
        return this.width - SIDEBAR_WIDTH - 18;
    }

    private int mapBottom() {
        return this.height - 34;
    }

    private double screenX(double sectionX) {
        return (12 + mapRight()) * 0.5 + (sectionX - this.centerX) * this.cell;
    }

    private double screenY(double sectionZ) {
        return (MAP_TOP + mapBottom()) * 0.5 + (sectionZ - this.centerZ) * this.cell;
    }

    private double sectionAtX(double mouseX) {
        return this.centerX + (mouseX - (12 + mapRight()) * 0.5) / this.cell;
    }

    private double sectionAtZ(double mouseY) {
        return this.centerZ + (mouseY - (MAP_TOP + mapBottom()) * 0.5) / this.cell;
    }

    private boolean isVisible(long section) {
        double x = screenX(RegionSectionPos.x(section)), y = screenY(RegionSectionPos.z(section));
        return x + this.cell >= 12 && x <= mapRight() && y + this.cell >= MAP_TOP && y <= mapBottom();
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
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, this.width, this.height, BACKGROUND);
        int right = mapRight(), bottom = mapBottom();
        g.fill(12, 8, this.width - 8, 28, PANEL);
        g.fill(12, MAP_TOP, right, bottom, 0xFF0B0F14);
        g.renderOutline(12, MAP_TOP, right - 12, bottom - MAP_TOP, BORDER);
        g.fill(right + 8, MAP_TOP, this.width - 8, bottom, PANEL);
        g.renderOutline(right + 8, MAP_TOP, this.width - right - 16, bottom - MAP_TOP, BORDER);

        for (Button button : buttons()) {
            g.fill(button.x(), 10, button.x() + button.width(), 26,
                button.active() ? BUTTON_ACTIVE : BUTTON);
            g.renderOutline(button.x(), 10, button.width(), 16, BORDER);
            g.drawCenteredString(this.font, button.label(), button.x() + button.width() / 2, 14, TEXT);
        }
        String zoomText = String.format(Locale.ROOT, "%.1fx", this.cell / DEFAULT_CELL);
        g.drawString(this.font, zoomText, this.width - 118 - this.font.width(zoomText), 14, MUTED, false);

        drawMap(g, 13, MAP_TOP + 1, right - 1, bottom - 1);

        g.enableScissor(right + 9, MAP_TOP + 1, this.width - 9, bottom - 1);
        drawSidebar(g, right + 16, MAP_TOP + 10, this.width - right - 32);
        g.disableScissor();

        String hint = tr("Wheel: zoom | Drag: move | Click list: go to region | Esc: close",
            "Колесо: масштаб | Тянуть: движение | Клик по списку: к региону | Esc: закрыть");
        g.drawString(this.font, this.font.plainSubstrByWidth(hint, this.width - 24), 12,
            this.height - 22, MUTED, false);
        // Do not call Screen.render() here: its default implementation applies menu blur.
    }

    private List<Button> buttons() {
        List<Button> result = new ArrayList<>();
        int x = 16;
        x = addButton(result, x, tr("World", "Мир"), !this.plots, () -> switchView(this.dimension, false));
        x = addButton(result, x, "Sable", this.plots, () -> switchView(this.dimension, true));
        List<String> dimensions = this.payload.dimensions();
        if (!dimensions.isEmpty()) {
            String next = dimensions.get((dimensions.indexOf(this.dimension) + 1) % dimensions.size());
            // The zoom label and its buttons need the right end of the bar.
            String label = this.font.plainSubstrByWidth(dimensionLabel(this.dimension),
                Math.max(20, this.width - x - 190)) + " »";
            addButton(result, x + 8, label, false, () -> switchView(next, this.plots));
        }
        result.add(new Button(this.width - 112, 20, "+", false,
            () -> zoom(1.25, (12 + mapRight()) * 0.5, (MAP_TOP + mapBottom()) * 0.5)));
        result.add(new Button(this.width - 88, 20, "−", false,
            () -> zoom(0.8, (12 + mapRight()) * 0.5, (MAP_TOP + mapBottom()) * 0.5)));
        result.add(new Button(this.width - 64, 20, "◎", false, () -> {
            this.cell = DEFAULT_CELL;
            centerView();
        }));
        return result;
    }

    private int addButton(List<Button> buttons, int x, String label, boolean active, Runnable action) {
        int width = this.font.width(label) + 12;
        buttons.add(new Button(x, width, label, active, action));
        return x + width + 4;
    }

    private String dimensionLabel(String id) {
        return switch (id) {
            case "minecraft:overworld" -> tr("Overworld", "Верхний мир");
            case "minecraft:the_nether" -> tr("Nether", "Нижний мир");
            case "minecraft:the_end" -> tr("The End", "Энд");
            default -> id;
        };
    }

    private void drawMap(GuiGraphics g, int left, int top, int right, int bottom) {
        if (this.payload.cells().isEmpty()) {
            g.drawCenteredString(this.font, this.pendingCenter ? tr("Loading...", "Загрузка...")
                : tr("No active regions here", "Здесь нет активных регионов"),
                (left + right) / 2, (top + bottom) / 2, 0xFFFFB45C);
            return;
        }
        g.enableScissor(left, top, right, bottom);
        // One batch for everything: unbatched fills would cost a draw call each.
        g.drawManaged(() -> {
            for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
                if (isVisible(c.section())) {
                    drawTerrain(g, c.section());
                    drawRegionCell(g, c);
                }
            }
        });
        Map<Integer, RegionVisualizationPayload.Cell> regions = regionCells();
        for (int id : regions.keySet()) {
            long section = middleCell(id).section();
            g.drawCenteredString(this.font, "#" + id,
                (int) screenX(RegionSectionPos.x(section) + 0.5),
                (int) screenY(RegionSectionPos.z(section) + 0.5) - 4, 0xFFFFFFFF);
        }
        drawPlayer(g);
        g.disableScissor();
    }

    private void drawTerrain(GuiGraphics g, long section) {
        int chunks = 1 << this.payload.sectionShift();
        chunksOf(section).forEach(chunk -> {
            Tile tile = this.tiles.get(chunk);
            if (tile != null) {
                drawTile(g, tile, (double) ChunkPos.getX(chunk) / chunks,
                    (double) ChunkPos.getZ(chunk) / chunks, this.cell / chunks / MapTilesPayload.SIDE);
            }
        });
    }

    private void drawTile(GuiGraphics g, Tile tile, double sectionX, double sectionZ, double sample) {
        int side = MapTilesPayload.SIDE;
        g.pose().pushPose();
        g.pose().translate(screenX(sectionX), screenY(sectionZ), 0);
        g.pose().scale((float) sample, (float) sample, 1.0F);
        for (int z = 0; z < side; z++) {
            int start = 0;
            // Equal neighbours in a row are drawn as one rectangle.
            for (int x = 1; x <= side; x++) {
                if (x == side || tile.colors()[z * side + x] != tile.colors()[z * side + start]) {
                    g.fill(start, z, x, z + 1, tile.colors()[z * side + start]);
                    start = x;
                }
            }
        }
        g.pose().popPose();
    }

    // A translucent heat tint, plus a border only where the region actually ends.
    private void drawRegionCell(GuiGraphics g, RegionVisualizationPayload.Cell c) {
        int sx = RegionSectionPos.x(c.section()), sz = RegionSectionPos.z(c.section());
        // Both edges come from the same function, so neighbours meet without gaps or overlap.
        int x0 = (int) Math.floor(screenX(sx)), x1 = (int) Math.floor(screenX(sx + 1));
        int y0 = (int) Math.floor(screenY(sz)), y1 = (int) Math.floor(screenY(sz + 1));
        int heat = heat(c.tickMillis());
        boolean selected = c.regionId() == this.selectedRegion;
        g.fill(x0, y0, x1, y1, heat & 0x00FFFFFF | (selected ? 0x55000000 : 0x38000000));
        // Split the cell into 3x3 parts and paint those that touch a foreign neighbour.
        int t = this.cell >= 12 ? 2 : 1;
        int[] xs = {x0, x0 + t, x1 - t, x1};
        int[] ys = {y0, y0 + t, y1 - t, y1};
        for (int part = 0; part < 9; part++) {
            int dx = part % 3 - 1, dz = part / 3 - 1;
            if (onBorder(sx, sz, dx, dz, c.regionId())) {
                g.fill(xs[dx + 1], ys[dz + 1], xs[dx + 2], ys[dz + 2],
                    selected ? 0xFFFFFFFF : heat);
            }
        }
    }

    // Edges depend on one neighbour; corners also on the diagonal, which closes inner corners.
    private boolean onBorder(int x, int z, int dx, int dz, int id) {
        if (dx == 0 && dz == 0) {
            return false;
        }
        return !(same(x + dx, z, id) && same(x, z + dz, id) && same(x + dx, z + dz, id));
    }

    private void drawPlayer(GuiGraphics g) {
        Minecraft client = Minecraft.getInstance();
        if (!showsPlayer() || client.player == null) {
            return;
        }
        double sectionBlocks = 16 << this.payload.sectionShift();
        int x = (int) Math.floor(screenX(client.player.getX() / sectionBlocks));
        int y = (int) Math.floor(screenY(client.player.getZ() / sectionBlocks));
        g.fill(x - 3, y - 3, x + 3, y + 3, 0xFF000000);
        g.fill(x - 2, y - 2, x + 2, y + 2, 0xFFFFFFFF);
    }

    private void drawSidebar(GuiGraphics g, int x, int y, int width) {
        Map<Integer, RegionVisualizationPayload.Cell> regions = regionCells();
        g.drawString(this.font, tr("Selected region", "Выбранный регион"), x, y, MUTED, false);
        RegionVisualizationPayload.Cell selected = regions.get(this.selectedRegion);
        if (selected == null) {
            wrapped(g, tr("Select a region on the map", "Выберите регион на карте"), x, y + 18, width, TEXT);
        } else {
            g.drawString(this.font, "#" + selected.regionId(), x, y + 22, TEXT, true);
            line(g, x, y + 42, width, tr("Tick time", "Время тика"),
                String.format(Locale.ROOT, "%.2f ms", selected.tickMillis()));
            line(g, x, y + 59, width, tr("Worker", "Поток"),
                selected.workerIndex() < 0 ? "—" : "T" + selected.workerIndex());
            line(g, x, y + 76, width, tr("Tick rate", "Частота тиков"),
                selected.tickDivisor() <= 1 ? "20 TPS" : "20 / " + selected.tickDivisor());
            line(g, x, y + 93, width, tr("Sections", "Секции"),
                Long.toString(this.payload.cells().stream()
                    .filter(c -> c.regionId() == selected.regionId()).count()));
        }
        g.fill(x, 154, x + width, 155, BORDER);
        g.drawString(this.font, tr("Regions", "Регионы") + " (" + regions.size() + ")",
            x, 162, MUTED, false);
        List<RegionVisualizationPayload.Cell> ordered = orderedRegions();
        this.listScroll = Math.max(0, Math.min(this.listScroll, ordered.size() - listRows()));
        int yy = LIST_TOP;
        for (int i = this.listScroll; i < ordered.size() && i < this.listScroll + listRows(); i++) {
            RegionVisualizationPayload.Cell c = ordered.get(i);
            g.fill(x, yy + 1, x + 7, yy + 8, heat(c.tickMillis()));
            String label = "#" + c.regionId() + "  "
                + String.format(Locale.ROOT, "%.1f ms", c.tickMillis())
                + (c.regionId() == this.payload.currentRegionId() ? tr("  you", "  вы") : "");
            g.drawString(this.font, label, x + 12, yy, c.regionId() == this.selectedRegion
                ? 0xFFFFFFFF : MUTED, false);
            yy += LIST_ROW;
        }
        // Footer, wrapped and anchored to the bottom of the panel.
        List<FormattedCharSequence> footer = footer(width);
        int footerY = mapBottom() - 4 - footer.size() * 10;
        for (FormattedCharSequence text : footer) {
            g.drawString(this.font, text, x, footerY, MUTED, false);
            footerY += 10;
        }
    }

    private List<FormattedCharSequence> footer(int width) {
        List<FormattedCharSequence> result = new ArrayList<>(this.font.split(Component.literal(
            tr("Updated every 2.5 seconds", "Обновление каждые 2,5 секунды")), width));
        result.addAll(this.font.split(Component.literal(tr("Parallel regions", "Параллельных регионов")
            + ": " + this.payload.parallelRegions()), width));
        return result;
    }

    private int listRows() {
        int footer = footer(this.width - mapRight() - 32).size() * 10;
        return Math.max(0, (mapBottom() - 8 - footer - LIST_TOP) / LIST_ROW);
    }

    private void wrapped(GuiGraphics g, String text, int x, int y, int width, int color) {
        for (FormattedCharSequence part : this.font.split(Component.literal(text), width)) {
            g.drawString(this.font, part, x, y, color, false);
            y += 10;
        }
    }

    // Values are right-aligned, so a long label cannot run into them or past the panel.
    private void line(GuiGraphics g, int x, int y, int width, String label, String value) {
        int valueX = x + width - this.font.width(value);
        g.drawString(this.font, this.font.plainSubstrByWidth(label, valueX - x - 4), x, y, MUTED, false);
        g.drawString(this.font, value, valueX, y, TEXT, false);
    }

    private List<RegionVisualizationPayload.Cell> orderedRegions() {
        return regionCells().values().stream()
            .sorted(Comparator.comparingDouble(RegionVisualizationPayload.Cell::tickMillis).reversed())
            .toList();
    }

    private Map<Integer, RegionVisualizationPayload.Cell> regionCells() {
        Map<Integer, RegionVisualizationPayload.Cell> result = new LinkedHashMap<>();
        for (RegionVisualizationPayload.Cell c : this.payload.cells()) {
            result.putIfAbsent(c.regionId(), c);
        }
        return result;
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

    private boolean isInsideMap(double mouseX, double mouseY) {
        return mouseX >= 12 && mouseX < mapRight() && mouseY >= MAP_TOP && mouseY < mapBottom();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (isInsideMap(mouseX, mouseY)) {
            pickOnMap(mouseX, mouseY);
            return true;
        }
        if (clickTopBar(mouseX, mouseY) || clickList(mouseX, mouseY)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void pickOnMap(double mouseX, double mouseY) {
        Integer owner = this.ownerBySection.get(RegionSectionPos.pack(
            (int) Math.floor(sectionAtX(mouseX)), (int) Math.floor(sectionAtZ(mouseY))));
        if (owner != null) {
            this.selectedRegion = owner;
        }
        this.dragging = true;
        this.dragX = mouseX;
        this.dragY = mouseY;
    }

    private boolean clickTopBar(double mouseX, double mouseY) {
        if (mouseY < 10 || mouseY >= 26) {
            return false;
        }
        for (Button top : buttons()) {
            if (mouseX >= top.x() && mouseX < top.x() + top.width()) {
                top.action().run();
                return true;
            }
        }
        return false;
    }

    private boolean clickList(double mouseX, double mouseY) {
        if (mouseX < mapRight() + 8 || mouseY < LIST_TOP) {
            return false;
        }
        int row = (int) (mouseY - LIST_TOP) / LIST_ROW;
        List<RegionVisualizationPayload.Cell> ordered = orderedRegions();
        if (row >= listRows() || this.listScroll + row >= ordered.size()) {
            return false;
        }
        centerOnRegion(ordered.get(this.listScroll + row).regionId());
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button,
                                double deltaX, double deltaY) {
        if (this.dragging && button == 0) {
            this.centerX -= (mouseX - this.dragX) / this.cell;
            this.centerZ -= (mouseY - this.dragY) / this.cell;
            this.dragX = mouseX;
            this.dragY = mouseY;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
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

    private record Tile(int[] colors, long received) {
    }

    private record Button(int x, int width, String label, boolean active, Runnable action) {
    }
}

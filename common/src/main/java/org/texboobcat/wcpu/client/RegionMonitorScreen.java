package org.texboobcat.wcpu.client;

import dev.architectury.networking.NetworkManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.level.ChunkPos;
import org.texboobcat.wcpu.network.MapTilesPayload;
import org.texboobcat.wcpu.network.MonitorRequestPayload;
import org.texboobcat.wcpu.network.RegionVisualizationPayload;
import org.texboobcat.wcpu.region.RegionSectionPos;
import org.texboobcat.wcpu.region.RegionThrottle;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/** Full-screen, client-only view of the last server-published region snapshot. */
public final class RegionMonitorScreen extends Screen {

    private static final int SIDEBAR_WIDTH = 180;
    // Pixels per section. The camera never fits all sections at once.
    private static final double DEFAULT_CELL = 32.0;
    private static final double MIN_CELL = 12.0;
    private static final double MAX_CELL = 256.0;
    private static final int LIST_ROW = 15;
    private static final int MAP_TOP = 34;
    private static final int LIST_TOP = 146;
    // Client ticks before an old tile is requested again, and before a lost request is retried.
    private static final long TILE_REFRESH = 200;
    private static final long TILE_RETRY = 40;

    private RegionVisualizationPayload payload;
    private final Map<Long, Integer> ownerBySection = new HashMap<>();
    private final MonitorTerrain terrain = new MonitorTerrain();
    // Client tick at which each map chunk last arrived.
    private final Map<Long, Long> received = new HashMap<>();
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
    private MonitorMenu menu;
    // Entry point for tools that will come later.
    private boolean editing;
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
            this.terrain.put(tile.chunk(), tile.colors());
            this.received.put(tile.chunk(), this.ticks);
        }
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
        this.terrain.clear();
        this.received.clear();
        this.requested.clear();
        this.menu = null;
        this.dimension = nextDimension;
        this.plots = nextPlots;
        this.pendingCenter = true;
        this.selectedRegion = -1;
        this.listScroll = 0;
        // Show an empty map until the new snapshot arrives.
        this.payload = new RegionVisualizationPayload(true, this.payload.sectionShift(), -1, 0,
            0, 0, this.payload.language(), true, false, nextDimension, nextPlots,
            this.payload.dimensions(), this.payload.workerLoads(), List.of());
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

    // Chunks never received come first, nearest to the middle of the view; old ones fill the rest.
    private long[] wantedChunks() {
        List<Long> visible = visibleChunks();
        int chunks = 1 << this.payload.sectionShift();
        double x = this.centerX * chunks, z = this.centerZ * chunks;
        Comparator<Long> nearest = Comparator.comparingDouble(chunk ->
            Math.hypot(ChunkPos.getX(chunk) + 0.5 - x, ChunkPos.getZ(chunk) + 0.5 - z));
        return Stream.concat(
                visible.stream().filter(c -> !this.received.containsKey(c)).sorted(nearest),
                visible.stream().filter(this::isOld).sorted(nearest))
            .filter(c -> this.ticks - this.requested.getOrDefault(c, -TILE_RETRY - 1) > TILE_RETRY)
            .limit(MonitorRequestPayload.MAX_CHUNKS)
            .mapToLong(Long::longValue)
            .peek(c -> this.requested.put(c, this.ticks))
            .toArray();
    }

    private boolean isOld(long chunk) {
        Long at = this.received.get(chunk);
        return at != null && this.ticks - at > TILE_REFRESH;
    }

    // The whole view in the world; on the Sable tab only the plots themselves.
    private List<Long> visibleChunks() {
        if (this.plots) {
            return this.payload.cells().stream()
                .filter(c -> isVisible(c.section()))
                .flatMap(c -> chunksOf(c.section()).boxed())
                .toList();
        }
        int chunks = 1 << this.payload.sectionShift();
        int x0 = (int) Math.floor(sectionAtX(13) * chunks);
        int x1 = (int) Math.floor(sectionAtX(mapRight()) * chunks);
        int z0 = (int) Math.floor(sectionAtZ(MAP_TOP) * chunks);
        int z1 = (int) Math.floor(sectionAtZ(mapBottom()) * chunks);
        return IntStream.rangeClosed(z0, z1).boxed()
            .flatMap(z -> IntStream.rangeClosed(x0, x1).mapToObj(cx -> ChunkPos.asLong(cx, z)))
            .toList();
    }

    private LongStream chunksOf(long section) {
        int side = 1 << this.payload.sectionShift();
        return IntStream.range(0, side * side).mapToLong(i -> ChunkPos.asLong(
            RegionSectionPos.x(section) * side + i % side,
            RegionSectionPos.z(section) * side + i / side));
    }

    @Override
    public void removed() {
        this.terrain.clear();
        this.received.clear();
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
        g.fill(0, 0, this.width, this.height, MonitorStyle.BACKGROUND);
        int right = mapRight(), bottom = mapBottom();
        g.fill(12, 6, this.width - 8, 30, MonitorStyle.PANEL);
        g.fill(12, MAP_TOP, right, bottom, MonitorStyle.PANEL);
        g.fill(right + 8, MAP_TOP, this.width - 8, bottom, MonitorStyle.PANEL);
        g.renderOutline(12, MAP_TOP, right - 12, bottom - MAP_TOP, MonitorStyle.BORDER);
        g.renderOutline(right + 8, MAP_TOP, this.width - right - 16, bottom - MAP_TOP,
            MonitorStyle.BORDER);

        drawTopBar(g, mouseX, mouseY);
        drawMap(g, 13, MAP_TOP + 1, right - 1, bottom - 1);
        drawLegend(g);

        g.enableScissor(right + 9, MAP_TOP + 1, this.width - 9, bottom - 1);
        drawSidebar(g, right + 16, MAP_TOP + 8, this.width - right - 32, mouseX, mouseY);
        g.disableScissor();

        String hint = tr("Wheel: zoom / scroll list   Drag: move   Right click: region menu   Esc: close",
            "Колесо: масштаб / список   Тянуть: движение   ПКМ: меню региона   Esc: закрыть");
        g.drawString(this.font, this.font.plainSubstrByWidth(hint, this.width - 24), 12,
            this.height - 22, MonitorStyle.MUTED, false);
        if (this.menu == null) {
            drawHover(g, mouseX, mouseY);
        } else {
            this.menu.draw(g, this.font, mouseX, mouseY, this.payload);
        }
        if (this.editing) {
            g.renderOutline(12, MAP_TOP, right - 12, bottom - MAP_TOP, MonitorStyle.ACCENT);
            g.drawString(this.font, tr("Edit mode: tools are coming later",
                "Режим редактирования: инструменты появятся позже"), 18, MAP_TOP + 6,
                MonitorStyle.ACCENT, true);
        }
        // Do not call Screen.render() here: its default implementation applies menu blur.
    }

    private void drawTopBar(GuiGraphics g, int mouseX, int mouseY) {
        for (Button button : buttons()) {
            boolean hover = mouseY >= 10 && mouseY < 26 && mouseX >= button.x()
                && mouseX < button.x() + button.width();
            g.fill(button.x(), 10, button.x() + button.width(), 26,
                hover ? MonitorStyle.HOVER : MonitorStyle.RAISED);
            if (button.active()) {
                g.fill(button.x(), 24, button.x() + button.width(), 26, MonitorStyle.ACCENT);
            }
            g.drawCenteredString(this.font, button.label(), button.x() + button.width() / 2, 14,
                button.active() ? MonitorStyle.TEXT : MonitorStyle.MUTED);
        }
        String zoomText = String.format(Locale.ROOT, "%.1fx", this.cell / DEFAULT_CELL);
        g.drawString(this.font, zoomText, this.width - 118 - this.font.width(zoomText), 14,
            MonitorStyle.MUTED, false);
    }

    // Colour alone is not enough, so every level is labelled with its range.
    private void drawLegend(GuiGraphics g) {
        int width = this.font.width("ms") + 8;
        for (String label : MonitorStyle.HEAT_LABELS) {
            width += this.font.width(label) + 16;
        }
        int x = 18, y = mapBottom() - 20;
        g.fill(x, y, x + width, y + 14, 0xE01B1F24);
        x += 4;
        g.drawString(this.font, "ms", x, y + 3, MonitorStyle.MUTED, false);
        x += this.font.width("ms") + 8;
        for (int i = 0; i < MonitorStyle.HEAT.length; i++) {
            g.fill(x, y + 4, x + 6, y + 10, MonitorStyle.HEAT[i]);
            g.drawString(this.font, MonitorStyle.HEAT_LABELS[i], x + 9, y + 3,
                MonitorStyle.TEXT, false);
            x += this.font.width(MonitorStyle.HEAT_LABELS[i]) + 16;
        }
    }

    // Block coordinates under the cursor and the region there.
    private void drawHover(GuiGraphics g, int mouseX, int mouseY) {
        if (this.dragging || !isInsideMap(mouseX, mouseY)) {
            return;
        }
        int blocks = 16 << this.payload.sectionShift();
        String position = "X " + (long) Math.floor(sectionAtX(mouseX) * blocks)
            + "  Z " + (long) Math.floor(sectionAtZ(mouseY) * blocks);
        Integer owner = this.ownerBySection.get(RegionSectionPos.pack(
            (int) Math.floor(sectionAtX(mouseX)), (int) Math.floor(sectionAtZ(mouseY))));
        List<Component> lines = new ArrayList<>();
        if (owner != null) {
            lines.add(Component.literal("#" + owner + "  " + String.format(Locale.ROOT, "%.2f ms",
                regionCells().get(owner).tickMillis())));
        }
        lines.add(Component.literal(position));
        g.renderComponentTooltip(this.font, lines, mouseX, mouseY);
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
        result.add(new Button(this.width - 36, 24, "✎", this.editing,
            () -> this.editing = !this.editing));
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
        g.enableScissor(left, top, right, bottom);
        int chunks = 1 << this.payload.sectionShift();
        this.terrain.draw(g, (12 + mapRight()) * 0.5, (MAP_TOP + mapBottom()) * 0.5,
            this.centerX * chunks, this.centerZ * chunks, this.cell / chunks);
        // The background is dimmed so that the regions on top of it stand out.
        g.fill(left, top, right, bottom, 0x40000000);
        // One batch for everything: unbatched fills would cost a draw call each.
        g.drawManaged(() -> this.payload.cells().stream()
            .filter(c -> isVisible(c.section()))
            .forEach(c -> drawRegionCell(g, c)));
        for (int id : regionCells().keySet()) {
            drawLabel(g, id);
        }
        drawPlayer(g);
        if (this.payload.cells().isEmpty()) {
            g.drawCenteredString(this.font, this.pendingCenter ? tr("Loading...", "Загрузка...")
                : tr("No active regions here", "Здесь нет активных регионов"),
                (left + right) / 2, (top + bottom) / 2, 0xFFFFC53D);
        }
        g.disableScissor();
    }

    private void drawLabel(GuiGraphics g, int id) {
        long section = middleCell(id).section();
        String label = "#" + id;
        int x = (int) screenX(RegionSectionPos.x(section) + 0.5);
        int y = (int) screenY(RegionSectionPos.z(section) + 0.5);
        int half = this.font.width(label) / 2 + 3;
        g.fill(x - half, y - 6, x + half, y + 6, 0xC0121417);
        g.drawCenteredString(this.font, label, x, y - 4, MonitorStyle.TEXT);
    }

    // A translucent heat tint, plus a border only where the region actually ends.
    private void drawRegionCell(GuiGraphics g, RegionVisualizationPayload.Cell c) {
        int sx = RegionSectionPos.x(c.section()), sz = RegionSectionPos.z(c.section());
        // Both edges come from the same function, so neighbours meet without gaps or overlap.
        int x0 = (int) Math.floor(screenX(sx)), x1 = (int) Math.floor(screenX(sx + 1));
        int y0 = (int) Math.floor(screenY(sz)), y1 = (int) Math.floor(screenY(sz + 1));
        int heat = MonitorStyle.heat(c.tickMillis());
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

    private void drawSidebar(GuiGraphics g, int x, int y, int width, int mouseX, int mouseY) {
        Map<Integer, RegionVisualizationPayload.Cell> regions = regionCells();
        drawSelected(g, x, y, width, regions.get(this.selectedRegion));
        g.fill(x, 127, x + width, 128, MonitorStyle.BORDER);
        g.drawString(this.font, tr("Regions by load", "Регионы по нагрузке") + " (" + regions.size() + ")",
            x, 133, MonitorStyle.MUTED, false);
        List<RegionVisualizationPayload.Cell> ordered = orderedRegions();
        this.listScroll = Math.max(0, Math.min(this.listScroll, ordered.size() - listRows()));
        for (int row = 0; row < listRows() && this.listScroll + row < ordered.size(); row++) {
            int top = LIST_TOP + row * LIST_ROW;
            boolean hover = mouseX >= x - 4 && mouseX < x + width && mouseY >= top
                && mouseY < top + LIST_ROW;
            drawRow(g, ordered.get(this.listScroll + row), x, top, width, hover);
        }
        drawScrollbar(g, x + width + 2, ordered.size());
        g.drawString(this.font, this.font.plainSubstrByWidth(
            tr("Parallel regions", "Параллельных") + ": " + this.payload.parallelRegions(), width),
            x, mapBottom() - 12, MonitorStyle.MUTED, false);
    }

    private void drawSelected(GuiGraphics g, int x, int y, int width,
                              RegionVisualizationPayload.Cell selected) {
        if (selected == null) {
            wrapped(g, tr("Select a region on the map or in the list",
                "Выберите регион на карте или в списке"), x, y + 4, width, MonitorStyle.MUTED);
            return;
        }
        g.fill(x, y, x + 3, y + 10, MonitorStyle.heat(selected.tickMillis()));
        g.drawString(this.font, tr("Region", "Регион") + " #" + selected.regionId(), x + 8, y + 1,
            MonitorStyle.TEXT, false);
        if (!this.plots) {
            dots(g, x + width - 4, y);
        }
        line(g, x, y + 18, width, tr("Tick time", "Время тика"),
            String.format(Locale.ROOT, "%.2f ms", selected.tickMillis()));
        line(g, x, y + 31, width, tr("Worker", "Поток"),
            selected.workerIndex() < 0 ? "—" : "T" + selected.workerIndex());
        line(g, x, y + 44, width, tr("Tick rate", "Частота тиков"),
            rateText(selected));
        line(g, x, y + 57, width, tr("Sections", "Секции"), Long.toString(this.payload.cells()
            .stream().filter(c -> c.regionId() == selected.regionId()).count()));
        long middle = middleCell(selected.regionId()).section();
        int blocks = 16 << this.payload.sectionShift();
        line(g, x, y + 70, width, "X / Z", ((long) RegionSectionPos.x(middle) * blocks + blocks / 2)
            + " / " + ((long) RegionSectionPos.z(middle) * blocks + blocks / 2));
    }

    private String rateText(RegionVisualizationPayload.Cell c) {
        if (c.forcedRung() >= 0) {
            return RegionThrottle.rungLabels().get(c.forcedRung()) + tr(" pinned", " закр.");
        }
        return c.tickDivisor() <= 1 ? "20 TPS" : "20 / " + c.tickDivisor();
    }

    private static void dots(GuiGraphics g, int x, int y) {
        for (int i = 0; i < 3; i++) {
            g.fill(x, y + 1 + i * 3, x + 2, y + 3 + i * 3, MonitorStyle.TEXT);
        }
    }

    private void drawRow(GuiGraphics g, RegionVisualizationPayload.Cell c, int x, int top, int width,
                         boolean hover) {
        boolean selected = c.regionId() == this.selectedRegion;
        if (selected || hover) {
            g.fill(x - 4, top, x + width, top + LIST_ROW - 1,
                selected ? MonitorStyle.HOVER : MonitorStyle.RAISED);
        }
        g.fill(x, top + 4, x + 6, top + 10, MonitorStyle.heat(c.tickMillis()));
        String name = "#" + c.regionId()
            + (c.regionId() == this.payload.currentRegionId() ? tr("  you", "  вы") : "");
        g.drawString(this.font, name, x + 11, top + 3, MonitorStyle.TEXT, false);
        // Marks of what an admin has set: the pinned rate and the chosen worker.
        String marks = (c.forcedRung() >= 0 ? RegionThrottle.rungLabels().get(c.forcedRung()) : "")
            + (c.pinnedWorker() >= 0 ? " T" + c.pinnedWorker() : "");
        g.drawString(this.font, marks, x + 17 + this.font.width(name), top + 3,
            MonitorStyle.ACCENT, false);
        String load = String.format(Locale.ROOT, "%.1f ms", c.tickMillis());
        int edge = x + width - (this.plots ? 4 : 14);
        g.drawString(this.font, load, edge - this.font.width(load), top + 3,
            MonitorStyle.MUTED, false);
        if (!this.plots) {
            dots(g, x + width - 6, top + 3);
        }
    }

    // Opens beside the given point, kept inside the window.
    private void openMenu(int regionId, double x, double y) {
        RegionVisualizationPayload.Cell c = regionCells().get(regionId);
        if (c == null || this.plots) {
            return;
        }
        this.selectedRegion = regionId;
        this.menu = new MonitorMenu(c, this.dimension, "ru".equals(this.payload.language()));
        this.menu.place((int) x, (int) y, this.width, this.height, this.payload.workerLoads().size());
    }

    private void drawScrollbar(GuiGraphics g, int x, int total) {
        int rows = listRows();
        if (total <= rows || rows == 0) {
            return;
        }
        int height = rows * LIST_ROW;
        int thumb = Math.max(8, height * rows / total);
        int top = LIST_TOP + (height - thumb) * this.listScroll / (total - rows);
        g.fill(x, LIST_TOP, x + 3, LIST_TOP + height, MonitorStyle.RAISED);
        g.fill(x, top, x + 3, top + thumb, MonitorStyle.MUTED);
    }

    private int listRows() {
        return Math.max(0, (mapBottom() - 16 - LIST_TOP) / LIST_ROW);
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
        g.drawString(this.font, this.font.plainSubstrByWidth(label, valueX - x - 4), x, y,
            MonitorStyle.MUTED, false);
        g.drawString(this.font, value, valueX, y, MonitorStyle.TEXT, false);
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

    private boolean isInsideMap(double mouseX, double mouseY) {
        return mouseX >= 12 && mouseX < mapRight() && mouseY >= MAP_TOP && mouseY < mapBottom();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (handleMenuClick(mouseX, mouseY)) {
            return true;
        }
        if (handleRegionContextClick(mouseX, mouseY, button)) {
            return true;
        }
        if (button == 0 && clickCardMenu(mouseX, mouseY)) {
            return true;
        }
        if (handleLeftClick(mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private boolean handleMenuClick(double mouseX, double mouseY) {
        if (this.menu == null) {
            return false;
        }
        if (!this.menu.click(mouseX, mouseY)) {
            this.menu = null;
        }
        return true;
    }

    private boolean handleRegionContextClick(double mouseX, double mouseY, int button) {
        if (button != 1 || !isInsideMap(mouseX, mouseY)) {
            return false;
        }
        Integer owner = ownerAt(mouseX, mouseY);
        if (owner != null) {
            openMenu(owner, mouseX, mouseY);
        }
        return true;
    }

    private boolean handleLeftClick(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return false;
        }
        if (isInsideMap(mouseX, mouseY)) {
            pickOnMap(mouseX, mouseY);
            return true;
        }
        return clickTopBar(mouseX, mouseY) || clickList(mouseX, mouseY);
    }

    private Integer ownerAt(double mouseX, double mouseY) {
        return this.ownerBySection.get(RegionSectionPos.pack(
            (int) Math.floor(sectionAtX(mouseX)), (int) Math.floor(sectionAtZ(mouseY))));
    }

    private boolean clickCardMenu(double mouseX, double mouseY) {
        if (mouseX < this.width - 28 || mouseY < MAP_TOP + 4 || mouseY >= MAP_TOP + 22
            || !regionCells().containsKey(this.selectedRegion) || this.plots) {
            return false;
        }
        openMenu(this.selectedRegion, mouseX - MonitorMenu.WIDTH, mouseY);
        return true;
    }

    private void pickOnMap(double mouseX, double mouseY) {
        Integer owner = ownerAt(mouseX, mouseY);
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
        int regionId = ordered.get(this.listScroll + row).regionId();
        // The dots at the right end of a row open the menu; the rest of the row goes there.
        if (!this.plots && mouseX >= this.width - 30) {
            openMenu(regionId, mouseX - MonitorMenu.WIDTH, mouseY);
        } else {
            centerOnRegion(regionId);
        }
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
        if (this.menu != null) {
            this.menu.scroll(scrollY);
            return true;
        }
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

    private record Button(int x, int width, String label, boolean active, Runnable action) {
    }
}

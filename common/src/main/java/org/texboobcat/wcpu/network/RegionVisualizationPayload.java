package org.texboobcat.wcpu.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.texboobcat.wcpu.Wcpu;

import java.util.ArrayList;
import java.util.List;

// Compact server snapshot consumed by the client-side region overlay and monitor.
public record RegionVisualizationPayload(boolean enabled, int sectionShift, int currentRegionId,
                                         int parallelRegions, long merges, long splits,
                                         String language, boolean monitor, boolean openMonitor,
                                         String dimension, boolean plots,
                                         List<String> dimensions, List<Float> workerLoads,
                                         List<Cell> cells) implements CustomPacketPayload {

    public static final int MAX_CELLS = 1024;
    public static final Type<RegionVisualizationPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(Wcpu.MODID, "region_visualization"));
    public static final StreamCodec<RegistryFriendlyByteBuf, RegionVisualizationPayload> STREAM_CODEC =
        StreamCodec.ofMember(RegionVisualizationPayload::write, RegionVisualizationPayload::read);

    public RegionVisualizationPayload {
        language = "ru".equalsIgnoreCase(language) ? "ru" : "en";
        dimensions = List.copyOf(dimensions);
        workerLoads = List.copyOf(workerLoads);
        cells = List.copyOf(cells);
        if (cells.size() > MAX_CELLS) {
            throw new IllegalArgumentException("too many visualization cells: " + cells.size());
        }
    }

    public static RegionVisualizationPayload disabled() {
        return new RegionVisualizationPayload(false, 0, -1, 0, 0, 0, "en", false, false, "", false,
            List.of(), List.of(), List.of());
    }

    private void write(RegistryFriendlyByteBuf buffer) {
        buffer.writeBoolean(this.enabled);
        buffer.writeVarInt(this.sectionShift);
        buffer.writeVarInt(this.currentRegionId + 1);
        buffer.writeVarInt(this.parallelRegions);
        buffer.writeVarLong(this.merges);
        buffer.writeVarLong(this.splits);
        buffer.writeUtf(this.language, 2);
        buffer.writeBoolean(this.monitor);
        buffer.writeBoolean(this.openMonitor);
        buffer.writeUtf(this.dimension);
        buffer.writeBoolean(this.plots);
        buffer.writeCollection(this.dimensions, (out, name) -> out.writeUtf(name));
        buffer.writeCollection(this.workerLoads, (out, load) -> out.writeFloat(load));
        buffer.writeVarInt(this.cells.size());
        for (Cell cell : this.cells) {
            buffer.writeLong(cell.section());
            buffer.writeVarInt(cell.regionId());
            buffer.writeVarInt(cell.workerIndex() + 1);
            buffer.writeVarInt(cell.tickDivisor());
            buffer.writeFloat(cell.tickMillis());
            buffer.writeByte(cell.forcedRung());
            buffer.writeByte(cell.pinnedWorker());
        }
    }

    private static RegionVisualizationPayload read(RegistryFriendlyByteBuf buffer) {
        boolean enabled = buffer.readBoolean();
        int sectionShift = buffer.readVarInt();
        int currentRegionId = buffer.readVarInt() - 1;
        int parallelRegions = buffer.readVarInt();
        long merges = buffer.readVarLong();
        long splits = buffer.readVarLong();
        String language = buffer.readUtf(2);
        boolean monitor = buffer.readBoolean();
        boolean openMonitor = buffer.readBoolean();
        String dimension = buffer.readUtf();
        boolean plots = buffer.readBoolean();
        List<String> dimensions = buffer.readList(in -> in.readUtf());
        List<Float> workerLoads = buffer.readList(in -> in.readFloat());
        int count = buffer.readVarInt();
        if (count < 0 || count > MAX_CELLS) {
            throw new IllegalArgumentException("invalid visualization cell count: " + count);
        }
        List<Cell> cells = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            cells.add(new Cell(buffer.readLong(), buffer.readVarInt(), buffer.readVarInt() - 1,
                buffer.readVarInt(), buffer.readFloat(), buffer.readByte(),
                buffer.readByte()));
        }
        return new RegionVisualizationPayload(enabled, sectionShift, currentRegionId,
            parallelRegions, merges, splits, language, monitor, openMonitor,
            dimension, plots, dimensions, workerLoads, cells);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public record Cell(long section, int regionId, int workerIndex, int tickDivisor,
                       float tickMillis, int forcedRung, int pinnedWorker) {
    }
}

package org.texboobcat.wcpu.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.material.MapColor;
import org.texboobcat.wcpu.network.MapTilesPayload;

import java.util.HashMap;
import java.util.Map;

// Map background kept as textures of 16x16 chunks, so drawing cost does not grow with detail.
final class MonitorTerrain {

    private static final int PAGE_CHUNKS = 16;
    private static final int PAGE_PIXELS = PAGE_CHUNKS * MapTilesPayload.SIDE;
    private final Map<Long, Page> pages = new HashMap<>();

    private static final class Page {
        private final DynamicTexture texture;
        private final ResourceLocation location;
        private boolean dirty;

        private Page() {
            this.texture = new DynamicTexture(new NativeImage(PAGE_PIXELS, PAGE_PIXELS, true));
            this.location = Minecraft.getInstance().getTextureManager()
                .register("wcpu_monitor", this.texture);
            this.dirty = true;
        }
    }

    void put(long chunk, byte[] data) {
        int side = MapTilesPayload.SIDE;
        if (data.length != side * side * 2) {
            return;
        }
        int x = ChunkPos.getX(chunk), z = ChunkPos.getZ(chunk);
        Page page = this.pages.computeIfAbsent(
            ChunkPos.asLong(Math.floorDiv(x, PAGE_CHUNKS), Math.floorDiv(z, PAGE_CHUNKS)),
            key -> new Page());
        NativeImage image = page.texture.getPixels();
        for (int i = 0; i < side * side; i++) {
            image.setPixelRGBA(Math.floorMod(x, PAGE_CHUNKS) * side + i % side,
                Math.floorMod(z, PAGE_CHUNKS) * side + i / side,
                abgr(data[i * 2] & 0x3F, data[i * 2 + 1]));
        }
        page.dirty = true;
    }

    private static int abgr(int id, int shadeIndex) {
        int rgb = MapColor.byId(id).col;
        if (rgb == 0) {
            return 0;
        }
        int shade = shadeIndex == 0 ? 180 : shadeIndex == 2 ? 255 : 220;
        return 0xFF000000
            | ((rgb & 255) * shade / 255) << 16
            | ((rgb >> 8 & 255) * shade / 255) << 8
            | (rgb >> 16 & 255) * shade / 255;
    }

    // originX/Y is where chunk (centerChunkX, centerChunkZ) lands on screen.
    void draw(GuiGraphics g, double originX, double originY, double centerChunkX,
              double centerChunkZ, double chunkSize) {
        RenderSystem.enableBlend();
        this.pages.forEach((key, page) -> {
            double x = originX + (ChunkPos.getX(key) * (double) PAGE_CHUNKS - centerChunkX) * chunkSize;
            double y = originY + (ChunkPos.getZ(key) * (double) PAGE_CHUNKS - centerChunkZ) * chunkSize;
            double size = PAGE_CHUNKS * chunkSize;
            if (x + size < 0 || x > g.guiWidth() || y + size < 0 || y > g.guiHeight()) {
                return;
            }
            if (page.dirty) {
                page.texture.upload();
                page.dirty = false;
            }
            g.pose().pushPose();
            g.pose().translate(x, y, 0);
            float scale = (float) (size / PAGE_PIXELS);
            g.pose().scale(scale, scale, 1.0F);
            g.blit(page.location, 0, 0, 0.0F, 0.0F, PAGE_PIXELS, PAGE_PIXELS, PAGE_PIXELS, PAGE_PIXELS);
            g.pose().popPose();
        });
    }

    void clear() {
        this.pages.values().forEach(page ->
            Minecraft.getInstance().getTextureManager().release(page.location));
        this.pages.clear();
    }
}

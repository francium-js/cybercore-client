package org.francium.cybercoreClient.client;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.ccbluex.liquidbounce.mcef.cef.MCEFRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/** Puts a browser's current frame on the screen, one texel per physical pixel. */
final class BrowserPainter {

    /**
     * Vanilla's premultiplied GUI pipeline with red and blue swapped while sampling: CEF hands over
     * BGRA pixels and MCEF stores them untouched in an RGBA8 texture. Done in a shader rather than
     * with a texture swizzle because the game no longer promises OpenGL underneath.
     *
     * <p>Registered as optional: a shader that fails to compile must not take the whole resource
     * reload down with it.
     */
    private static final RenderPipeline BGRA_PREMULTIPLIED = RenderPipelines.registerOptional(
            RenderPipeline.builder(RenderPipelines.GUI_TEXTURED_SNIPPET)
                    .withLocation(id("pipeline/browser_bgra"))
                    .withFragmentShader(id("core/browser_bgra"))
                    .withColorTargetState(
                            new ColorTargetState(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA))
                    .build()
    );

    private BrowserPainter() {
    }

    /** Loads the class, and with it the registration, before the first resource reload. */
    static void register() {
    }

    /**
     * Covers the window with the browser's frame.
     *
     * <p>Drawn in physical pixels, not in GUI units: the game rounds the GUI size up to whole
     * units, so a full-screen quad measured in those is up to a unit larger than the window (2562
     * pixels for 2560 at GUI scale 3), and a frame stretched over it comes out blurred.
     */
    static void draw(GuiGraphicsExtractor graphics, CybercoreBrowser browser) {
        if (!browser.isTextureReady()) {
            return;
        }
        MCEFRenderer renderer = browser.getRenderer();
        Window window = Minecraft.getInstance().getWindow();
        int width = coveredPixels(renderer.getTextureWidth(), window.getWidth());
        int height = coveredPixels(renderer.getTextureHeight(), window.getHeight());

        float physicalPixel = 1f / window.getGuiScale();
        graphics.pose().pushMatrix();
        graphics.pose().scale(physicalPixel, physicalPixel);
        graphics.blit(pipelineFor(renderer), browser.getTextureLocation(),
                0, 0, 0f, 0f, width, height, width, height);
        graphics.pose().popMatrix();
    }

    /**
     * The frame's own size when it fits the window. An odd window size at device scale 2 leaves the
     * frame one pixel larger, and that pixel is better cut off than squeezed in. Any other
     * difference is a frame from before a resize: stretched until Chromium delivers the next one.
     */
    static int coveredPixels(int frame, int window) {
        return Math.abs(frame - window) <= 1 ? frame : window;
    }

    private static RenderPipeline pipelineFor(MCEFRenderer renderer) {
        // Drawing with a pipeline the game could not compile crashes it. Swapped colours do not.
        return needsChannelSwap(renderer)
                && RenderSystem.getCompiledPipelineNullable(BGRA_PREMULTIPLIED) != null
                ? BGRA_PREMULTIPLIED
                : RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA;
    }

    /**
     * Software frames are BGRA by contract. For GPU-shared ones which way round the channels come
     * out has differed by driver, so there the config file has the last word.
     */
    private static boolean needsChannelSwap(MCEFRenderer renderer) {
        return renderer.isBGRA() && (!renderer.isAccelerated() || CybercoreConfig.isSwapRedBlue());
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("cybercore-client", path);
    }
}

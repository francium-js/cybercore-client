package org.francium.cybercoreClient.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.ccbluex.liquidbounce.mcef.cef.MCEFBrowser;
import net.ccbluex.liquidbounce.mcef.cef.MCEFRenderer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * The pipelines browser frames are drawn with.
 *
 * <p>CEF hands over BGRA pixels and MCEF stores them untouched in an RGBA8 texture, on the software
 * path as well as the GPU one, so somebody has to swap red and blue while sampling. That is done in
 * a shader rather than with a texture swizzle because the game no longer promises OpenGL underneath.
 */
final class BrowserPipelines {

    /**
     * Vanilla's premultiplied GUI pipeline plus the channel swap. Registered as optional: a shader
     * that fails to compile must not take the whole resource reload down with it.
     */
    private static final RenderPipeline BGRA_PREMULTIPLIED = RenderPipelines.registerOptional(
            RenderPipeline.builder(RenderPipelines.GUI_TEXTURED_SNIPPET)
                    .withLocation(id("pipeline/browser_bgra"))
                    .withFragmentShader(id("core/browser_bgra"))
                    .withColorTargetState(
                            new ColorTargetState(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA))
                    .build()
    );

    private BrowserPipelines() {
    }

    /** Loads the class, and with it the registration, before the first resource reload. */
    static void register() {
    }

    static RenderPipeline forBrowser(MCEFBrowser browser) {
        // Drawing with a pipeline the game could not compile crashes it. Swapped colours do not.
        return needsChannelSwap(browser.getRenderer())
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

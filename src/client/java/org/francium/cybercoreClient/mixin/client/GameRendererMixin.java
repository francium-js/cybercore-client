package org.francium.cybercoreClient.mixin.client;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.francium.cybercoreClient.client.McefBootstrap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Drives CEF's message loop from Minecraft's frame loop - MCEF's JCEF fork leaves
 * {@code doMessageLoopWork} empty, so nothing pumps CEF unless we do.
 *
 * <p>It has to be here rather than on a tick: CEF paints back on whichever thread runs the loop,
 * and MCEF's paint handlers upload to the GPU with no thread hop.
 *
 * <p>The game builds a frame in two steps, {@code extract} and then {@code render}, and the GUI
 * holds on to the browser's texture view from one to the other. A paint after a resize closes that
 * view, so the loop must never be pumped between the two - only before the first and after the last.
 */
@Mixin(GameRenderer.class)
public class GameRendererMixin {

    @Inject(method = "extract", at = @At("HEAD"))
    private void cybercore$pumpCef(DeltaTracker deltaTracker, boolean advanceGameTime, CallbackInfo info) {
        McefBootstrap.pumpMessageLoop();
    }

    /**
     * Second pump per frame, at the tail. With V-sync the render thread spends most of its time
     * parked in the swap, and a browser frame born mid-game-frame would otherwise wait for the
     * NEXT frame's head pump - up to a whole display interval of extra latency, and when the
     * game drops a vblank, two browser frames arrive glued together. A delivery point on each
     * side of the frame halves both effects; an empty pump costs microseconds.
     */
    @Inject(method = "render", at = @At("TAIL"))
    private void cybercore$pumpCefTail(CallbackInfo info) {
        McefBootstrap.pumpMessageLoop();
    }
}

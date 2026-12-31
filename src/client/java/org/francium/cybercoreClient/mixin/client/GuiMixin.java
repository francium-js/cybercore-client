package org.francium.cybercoreClient.mixin.client;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.francium.cybercoreClient.client.BrowserOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@code Gui.extractRenderState} is the one funnel every piece of 2D the game shows passes through -
 * HUD, chat, menu screens, the title screen, loading screens and the resource-pack overlay - and
 * its tail is past them all, so the browser's transparent notification layer lands on top of each
 * of them (see BrowserOverlay).
 */
@Mixin(Gui.class)
public class GuiMixin {

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void cybercore$extractBrowserLayer(DeltaTracker deltaTracker, boolean shouldRenderLevel,
                                               boolean resourcesLoaded, CallbackInfo info,
                                               @Local GuiGraphicsExtractor graphics) {
        BrowserOverlay.extract(graphics);
    }
}

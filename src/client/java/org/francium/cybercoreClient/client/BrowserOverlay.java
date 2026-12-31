package org.francium.cybercoreClient.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Draws the overlay browser - the notification layer - on top of whatever the game is currently
 * showing: the HUD, chat, any menu, the title screen, loading screens, and the platform screen
 * itself. Hooked from the tail of {@code Gui.extractRenderState} (see GuiMixin), after
 * everything vanilla has been extracted, in a stratum of its own: a notification is never hidden
 * behind the thing the player happens to be looking at.
 *
 * <p>This browser hosts nothing but layers meant to float over the world, so there is no gate to
 * keep: whatever its texture holds is drawn over transparency, and the worst a stale frame can
 * show is an outdated toast. It shares the platform's frame path, and with it
 * whatever trouble a driver has with GPU frames - one toggle switches both layers to software.
 */
public final class BrowserOverlay {

    private BrowserOverlay() {
    }

    public static void extract(GuiGraphicsExtractor graphics) {
        // Until the first resource load is over the game knows vanilla's shaders only, not the one
        // browser frames are drawn with (see BrowserPainter).
        if (!McefBootstrap.isReady() || !Minecraft.getInstance().isGameLoadFinished()) {
            return;
        }
        CybercoreBrowser browser = CybercoreClientClient.overlayBrowser;
        if (browser == null) {
            return;
        }
        browser.fitToWindow();
        graphics.nextStratum();
        BrowserPainter.draw(graphics, browser);
    }
}

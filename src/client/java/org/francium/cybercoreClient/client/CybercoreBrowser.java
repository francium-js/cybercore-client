package org.francium.cybercoreClient.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.ccbluex.liquidbounce.mcef.MCEFPlatform;
import net.ccbluex.liquidbounce.mcef.cef.MCEFBrowser;
import net.ccbluex.liquidbounce.mcef.cef.MCEFBrowserSettings;
import net.ccbluex.liquidbounce.mcef.cef.MCEFClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.event.CefKeyEvent;
import org.cef.event.CefMouseWheelEvent;
import org.cef.handler.CefScreenInfo;
import org.lwjgl.sdl.SDLKeyboard;

import java.awt.Rectangle;

/**
 * {@link MCEFBrowser} plus what the mod needs from a browser: true HiDPI on the software path and
 * touchpad-grade wheel input. Subclassing is the fork's own intended escape hatch ("in case a mod
 * wants to extend MCEFBrowser and override the repaint logic").
 */
final class CybercoreBrowser extends MCEFBrowser {

    /** Fixed at creation, like the rendering path itself: the two may differ per browser. */
    private final boolean acceleratedFrames;

    /** True DIP scaling (device scale factor + coordinate conversion) vs the zoom fallback. */
    private final boolean dipScaling;

    CybercoreBrowser(MCEFClient client, String url, boolean transparent, MCEFBrowserSettings settings,
                     boolean acceleratedFrames, boolean dipScaling) {
        super(client, url, transparent, settings);
        this.acceleratedFrames = acceleratedFrames;
        this.dipScaling = dipScaling;
    }

    boolean isAcceleratedFrames() {
        return acceleratedFrames;
    }

    boolean usesDipScaling() {
        return dipScaling;
    }

    // ---- HiDPI ------------------------------------------------------------------------------
    //
    // Callers speak framebuffer pixels; a DIP-scaled browser converts sizes and mouse
    // coordinates to logical units here, at the boundary, and reports the OS scale as the
    // device scale factor - Chromium then rasters at full native resolution (sharp on retina).
    //
    // Only where proven to work: the accelerated path's frame filter chokes on a scale factor,
    // and Windows software rendering ignores the reported factor outright. So true DIP is a
    // macOS-software affair; everyone else runs at scale 1 with the OS scale folded into page
    // zoom (see syncBrowserZoom).

    private int toDip(int pixels) {
        if (!dipScaling) {
            return pixels;
        }
        return Math.max(1, Math.round(pixels / CybercoreClientClient.displayScale()));
    }

    /**
     * Framebuffer pixels to the page's CLIENT coordinates - the space getBoundingClientRect and
     * clientX live in, which the toast rectangles are reported in. Client pixels sit behind BOTH
     * scaling stages: the device scale factor (DIP browsers) and the page zoom - and since one
     * path puts the OS scale into the factor and the other into zoom, the combined divisor is
     * the same product either way: contentScale times the player's multiplier.
     */
    int toClientCoord(int pixels) {
        return (int) Math.round(pixels / CybercoreClientClient.effectivePageScale());
    }

    @Override
    public void resize(int width, int height) {
        super.resize(toDip(width), toDip(height));
    }

    @Override
    public void sendMouseMove(int mouseX, int mouseY) {
        super.sendMouseMove(toDip(mouseX), toDip(mouseY));
    }

    @Override
    public void sendMousePress(int mouseX, int mouseY, int button) {
        super.sendMousePress(toDip(mouseX), toDip(mouseY), button);
    }

    @Override
    public void sendMouseRelease(int mouseX, int mouseY, int button) {
        super.sendMouseRelease(toDip(mouseX), toDip(mouseY), button);
    }

    @Override
    public void sendMouseWheel(int mouseX, int mouseY, double amount) {
        super.sendMouseWheel(toDip(mouseX), toDip(mouseY), amount);
    }

    /**
     * The wheel with everything MCEF's own overload throws away: the horizontal axis and the
     * keyboard modifiers.
     *
     * <p>Both matter for touchpads. Pinch-to-zoom never reaches an app as a gesture - Windows
     * precision drivers synthesize it as ctrl+wheel, and a map only zooms if the page actually
     * sees the ctrl - while two-finger horizontal panning arrives as scrollX, which the
     * single-axis overload drops on the floor. The event struct has one delta, so the horizontal
     * axis rides the web's own convention of shift+wheel meaning sideways.
     *
     * <p>Its sign is flipped on the way: SDL counts scrolling to the right as positive, Chromium
     * scrolling to the left.
     *
     * @param modifiers already converted by {@link SdlModifiers}
     */
    void sendMouseWheel(int mouseX, int mouseY, double scrollX, double scrollY, int modifiers) {
        int x = toDip(mouseX);
        int y = toDip(mouseY);
        if (scrollY != 0) {
            sendWheel(x, y, scrollY, modifiers);
        }
        if (scrollX != 0) {
            sendWheel(x, y, -scrollX, modifiers | SdlModifiers.SHIFT);
        }
    }

    /** MCEF's feel adjustments, replicated: mac deltas pass through, mouse wheels get snapped. */
    private void sendWheel(int x, int y, double amount, int modifiers) {
        if (!MCEFPlatform.getPlatform().isMacOS()) {
            amount = amount < 0 ? Math.floor(amount) : Math.ceil(amount);
            amount *= 3;
        }
        sendMouseWheelEvent(new CefMouseWheelEvent(
                CefMouseWheelEvent.WHEEL_UNIT_SCROLL, x, y, amount, modifiers));
    }

    /** Enter as a character, with the modifiers MCEF's own overload no longer takes. */
    void sendEnterTyped(int modifiers) {
        sendKeyEvent(new CefKeyEvent(CefKeyEvent.KEY_TYPE, '\r', '\r', modifiers));
    }

    /**
     * Copy, paste and the rest on a Windows machine whose active layout has no Latin letters.
     *
     * <p>JCEF finds out which key was pressed by looking its Latin letter up in the active layout.
     * A Ukrainian one has no "v" to find, so Chromium is told that no key at all went down and
     * ctrl+V does nothing. The commands themselves are still there to be called directly.
     *
     * @return true when the shortcut was handled here and must not be forwarded as a key
     */
    boolean runEditShortcut(KeyEvent event) {
        if (!MCEFPlatform.getPlatform().isWindows()
                || !event.hasControlDown() || event.hasAltDown()
                || !isTypedInNonLatinScript(event)) {
            return false;
        }
        CefFrame frame = getFocusedFrame();
        if (frame == null) {
            return false;
        }
        switch (event.keycode()) {
            case InputConstants.KEYCODE_C -> frame.copy();
            case InputConstants.KEYCODE_V -> frame.paste();
            case InputConstants.KEYCODE_X -> frame.cut();
            case InputConstants.KEYCODE_A -> frame.selectAll();
            case InputConstants.KEYCODE_Y -> frame.redo();
            case InputConstants.KEYCODE_Z -> {
                if (event.hasShiftDown()) {
                    frame.redo();
                } else {
                    frame.undo();
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Key events always name a Latin letter; asking for the scancode gives the layout's own. */
    private static boolean isTypedInNonLatinScript(KeyEvent event) {
        return SDLKeyboard.SDL_GetKeyFromScancode(event.key(), (short) 0, false) > 0x7F;
    }

    @Override
    public boolean getScreenInfo(CefBrowser browser, CefScreenInfo screenInfo) {
        if (!dipScaling) {
            return super.getScreenInfo(browser, screenInfo);
        }
        float scale = CybercoreClientClient.displayScale();
        var window = Minecraft.getInstance().getWindow();
        Rectangle rect = new Rectangle(0, 0,
                Math.max(1, Math.round(window.getWidth() / scale)),
                Math.max(1, Math.round(window.getHeight() / scale)));
        screenInfo.Set(scale, 32, 8, false, rect, rect);
        return true;
    }
}

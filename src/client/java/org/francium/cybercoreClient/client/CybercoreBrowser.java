package org.francium.cybercoreClient.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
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
 * {@link MCEFBrowser} plus what the mod needs from a browser: true HiDPI and touchpad-grade wheel
 * input. Subclassing is the fork's own intended escape hatch ("in case a mod wants to extend
 * MCEFBrowser and override the repaint logic").
 */
final class CybercoreBrowser extends MCEFBrowser {

    private final boolean acceleratedFrames;

    /**
     * Physical pixels per page unit (DIP), as reported to Chromium, for the browser's whole life.
     *
     * <p>It must never change on a live browser: Chromium re-reads it on the next resize and then
     * stops painting for good (seen on CEF 152). When the window moves to a display with another
     * scale, page zoom makes up the difference instead (see syncBrowserZoom).
     */
    private final float deviceScale;

    private int fittedWidth = 0;
    private int fittedHeight = 0;

    CybercoreBrowser(MCEFClient client, String url, boolean transparent, MCEFBrowserSettings settings,
                     boolean acceleratedFrames, float deviceScale) {
        super(client, url, transparent, settings);
        this.acceleratedFrames = acceleratedFrames;
        this.deviceScale = deviceScale;
    }

    boolean isAcceleratedFrames() {
        return acceleratedFrames;
    }

    float deviceScale() {
        return deviceScale;
    }

    // ---- HiDPI ------------------------------------------------------------------------------
    //
    // Callers speak framebuffer pixels. Sizes and mouse coordinates are converted to DIP here, at
    // the boundary, and Chromium rasters them back at the device scale - so a frame always has as
    // many pixels as the window does.

    /** Makes the page as large as the window. Costs nothing while the size stays the same. */
    void fitToWindow() {
        Window window = Minecraft.getInstance().getWindow();
        int width = Math.max(1, window.getWidth());
        int height = Math.max(1, window.getHeight());
        if (width == fittedWidth && height == fittedHeight) {
            return;
        }
        fittedWidth = width;
        fittedHeight = height;
        resize(Math.max(1, toDip(width)), Math.max(1, toDip(height)));
    }

    private int toDip(int pixels) {
        return Math.round(pixels / deviceScale);
    }

    @Override
    public boolean getScreenInfo(CefBrowser browser, CefScreenInfo screenInfo) {
        Rectangle view = browser_rect_.getBounds();
        screenInfo.Set(deviceScale, 32, 8, false, view, view);
        return true;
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
}

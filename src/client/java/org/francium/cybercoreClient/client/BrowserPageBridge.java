package org.francium.cybercoreClient.client;

import net.ccbluex.liquidbounce.mcef.MCEF;
import net.minecraft.client.Minecraft;
import org.cef.CefSettings;
import org.cef.browser.CefBrowser;
import org.cef.handler.CefDisplayHandlerAdapter;

/**
 * Everything the pages tell the mod. The console is the transport: a page prints a line with one of
 * the prefixes below, and this is the one place that reads them.
 */
final class BrowserPageBridge {

    /** Text field focus, about once a second per frame (see BrowserTextInputTracker). */
    private static final String TEXT_INPUT = "[cybercore-input]";

    /**
     * Escape had nothing left to close on the page, so the screen itself goes. The stack of open
     * modals lives in the front-end, and the front-end decides; a count mirrored on this side could
     * only ever be a stale copy.
     */
    private static final String ESCAPE = "[cybercore-esc]close";

    /** Browser scale in percent, from the slider on the site's settings page, sent on release. */
    private static final String SCALE = "[cybercore-scale]";

    /** The GPU/CPU frame choice from the same page, repeated on every load. */
    private static final String GPU_FRAMES = "[cybercore-accel]";

    /** Bounding boxes of the toasts on screen, from the overlay page (see BrowserToastRects). */
    private static final String TOAST_RECTS = "[cc-toast-rects]";

    /**
     * A notification born on the platform page - the debug page's demo buttons, a president seeing
     * their own tax change - as JSON. Toasts exist only in the overlay browser, so it is replayed
     * there. Those that come over the websocket need none of this: both pages hold their own socket.
     */
    private static final String TOAST_FORWARD = "[cc-toast-fwd]";

    private BrowserPageBridge() {
    }

    static void register() {
        MCEF.INSTANCE.getClient().addDisplayHandler(new CefDisplayHandlerAdapter() {
            @Override
            public boolean onConsoleMessage(CefBrowser browser, CefSettings.LogSeverity level,
                                            String message, String source, int line) {
                if (message == null || !CybercoreClientClient.isOurBrowser(browser)) {
                    return false;
                }
                if (message.startsWith(TEXT_INPUT)) {
                    BrowserTextInputTracker.accept(message.substring(TEXT_INPUT.length()));
                    return true;
                }
                BrowserConsoleLog.log(browser, level, message, source, line);
                return CybercoreClientClient.isOverlayBrowser(browser)
                        ? fromOverlay(message)
                        : fromPlatform(message);
            }
        });
    }

    static String textInputPrefix() {
        return TEXT_INPUT;
    }

    private static boolean fromOverlay(String message) {
        if (!message.startsWith(TOAST_RECTS)) {
            return false;
        }
        BrowserToastRects.accept(message.substring(TOAST_RECTS.length()));
        return true;
    }

    private static boolean fromPlatform(String message) {
        Minecraft client = Minecraft.getInstance();
        if (message.equals(ESCAPE)) {
            client.execute(CybercoreClientClient::closePlatformScreen);
        } else if (message.startsWith(SCALE)) {
            try {
                int percent = Integer.parseInt(message.substring(SCALE.length()).trim());
                client.execute(() -> CybercoreConfig.setBrowserScalePercent(percent));
            } catch (NumberFormatException ignored) {
                // Not a number, nothing to apply.
            }
        } else if (message.startsWith(GPU_FRAMES)) {
            boolean enabled = "true".equals(message.substring(GPU_FRAMES.length()).trim());
            client.execute(() -> CybercoreClientClient.applyGpuFrames(enabled));
        } else if (message.startsWith(TOAST_FORWARD)) {
            forwardToast(message.substring(TOAST_FORWARD.length()));
        } else {
            return false;
        }
        return true;
    }

    private static void forwardToast(String json) {
        CybercoreBrowser overlay = CybercoreClientClient.overlayBrowser;
        // Injected as a literal. Both pages are the same trusted origin; the shape check just keeps
        // garbage out of a script.
        if (overlay == null || !json.startsWith("{")) {
            return;
        }
        overlay.executeJavaScript(
                "(function(){if(typeof window.__ccShowForwardedNotification==='function')"
                        + "{window.__ccShowForwardedNotification(" + json + ");}})();",
                overlay.getURL(),
                0
        );
    }
}

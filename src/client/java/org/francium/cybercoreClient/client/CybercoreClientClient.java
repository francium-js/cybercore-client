package org.francium.cybercoreClient.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.Window;
import net.ccbluex.liquidbounce.mcef.MCEF;
import net.ccbluex.liquidbounce.mcef.MCEFPlatform;
import net.ccbluex.liquidbounce.mcef.cef.MCEFBrowser;
import net.ccbluex.liquidbounce.mcef.cef.MCEFBrowserSettings;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.resources.Identifier;
import org.lwjgl.sdl.SDLVideo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Two MCEF browsers, one web app each, no shared state between the two layers.
 *
 * <p><b>Overlay browser</b> ({@code ccRole=overlay}): the floating notification layer and the
 * in-world glitch layer - everything the player must see while playing. Painted on top of
 * everything the game shows - world, chat, menus, loading screens and the platform screen itself
 * - always. Signals the server sends about the world (see ClientEvents, PlayerPositionBridge)
 * go here, because this is the copy that is on screen out there.
 *
 * <p><b>UI browser</b> ({@code ccRole=platform}): the whole platform, permanently expanded,
 * state preserved across closes. Its texture is painted exclusively while {@link BrowserScreen}
 * is open, so "the platform stuck over the world" is impossible by construction.
 *
 * <p>Both run on the same frame path - GPU-shared by default, software when the player flips
 * {@code gpuFrames} (config/site toggle) - and at the same frame rate. Never one on each.
 *
 * <p>Input: clicks and hover inside a toast's reported rectangle go to the overlay browser
 * (BrowserToastRects holds the live map), everything else goes to the UI browser or the
 * screen under the cursor.
 */
public class CybercoreClientClient implements ClientModInitializer {

    private static final Logger LOGGER = LoggerFactory.getLogger("cybercore-client");

    static final String ITEMS_PATH = "/items";

    /** The overlay page parks its router here; the layer it paints lives outside the router. */
    static final String NOTHING_PATH = "/nothing";

    private static KeyMapping browserKey;

    /** The platform. Painted only while BrowserScreen is open. */
    static CybercoreBrowser uiBrowser;

    /** The notification layer. Painted over everything, always. */
    static CybercoreBrowser overlayBrowser;

    /** True while the in-game browser screen is open. */
    private static boolean platformShown = false;

    @Override
    public void onInitializeClient() {
        // Its own category rather than MISC: in a large modpack the miscellaneous section holds
        // dozens of entries, and a single foreign bind in the middle of it is as good as hidden.
        browserKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping(
                        "key.cybercore.browser",
                        InputConstants.Type.KEYBOARD,
                        InputConstants.KEY_B,
                        KeyMapping.Category.register(
                                Identifier.fromNamespaceAndPath("cybercore-client", "cybercore"))
                )
        );

        BrowserPainter.register();

        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            // The main menu is the other place the platform may open from. Key mappings never
            // fire while a screen is up (the screen owns the keyboard), so the title screen gets
            // its own key hook; in chat, B stays a letter.
            if (screen instanceof TitleScreen) {
                ScreenKeyboardEvents.allowKeyPress(screen).register((s, event) -> {
                    if (!matchesBrowserKey(event)) {
                        return true;
                    }
                    toggleBrowserScreen(client);
                    return false;
                });
            }

            // Toasts hang over every screen, so a click on one must reach the overlay browser
            // instead of the screen under it - chat, inventory, menus. BrowserScreen routes its
            // own input (hover included) and is left alone here.
            if (!(screen instanceof BrowserScreen)) {
                ScreenMouseEvents.allowMouseClick(screen).register((s, event) -> {
                    if (!isToastAtGui(event.x(), event.y()) || overlayBrowser == null) {
                        return true;
                    }
                    overlayBrowser.sendMousePress(toFbX(event.x()), toFbY(event.y()), event.button());
                    return false;
                });
                ScreenMouseEvents.allowMouseRelease(screen).register((s, event) -> {
                    if (!isToastAtGui(event.x(), event.y()) || overlayBrowser == null) {
                        return true;
                    }
                    overlayBrowser.sendMouseRelease(toFbX(event.x()), toFbY(event.y()), event.button());
                    return false;
                });
            }
        });

        CybercoreServer.register();

        ClientEvents.register();

        PlayerPositionBridge.register();

        McefBootstrap.start(successful -> {
            if (successful) {
                onBrowserBackendReady();
            } else {
                LOGGER.error("MCEF failed to initialize, the browser is unavailable.");
            }
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            closeBrowserQuietly(uiBrowser);
            closeBrowserQuietly(overlayBrowser);
            uiBrowser = null;
            overlayBrowser = null;
            // Ours to call with MCEF: left running, the jcef helpers outlive the game.
            McefBootstrap.shutdown();
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            refreshContentScale();
            syncBrowserZoom();
            syncBrowserFrameRate();
            BrowserLoadGuard.tick();
            McefBootstrap.tickCookieFlush();
            tickPageStateReassert();

            // The invariant: the platform is shown for as long as its screen is. Screens can
            // disappear by routes that never reach removed() - dying, a kick, a server-opened
            // container, quitting to the menu. The flag only drives the page's sounds and
            // refetches now - visibility is the mod's own draw decision - but stale "open"
            // would keep the platform's music playing under the game.
            if (!(client.gui.screen() instanceof BrowserScreen)) {
                deactivatePlatform();
            }

            // One toggle per tick, however many presses queued up - acting on each in turn made an
            // even number cancel itself out. Clicks only ever register in-world with no screen
            // open (the title screen path goes through its own key hook); anything queued outside
            // a world is drained here so it cannot replay on the way back in.
            boolean toggleRequested = false;
            while (browserKey.consumeClick()) {
                toggleRequested = true;
            }
            if (!toggleRequested || client.level == null) {
                return;
            }

            toggleBrowserScreen(client);
        });
    }

    private static void toggleBrowserScreen(Minecraft client) {
        if (!McefBootstrap.isReady()) {
            LOGGER.warn("MCEF is not ready yet, cannot open browser.");
            return;
        }

        ensureBrowsers();
        if (!closePlatformScreen()) {
            activatePlatform();
            client.gui.setScreen(new BrowserScreen(uiBrowser));
        }
    }

    /** @return false when there was no platform screen to close */
    static boolean closePlatformScreen() {
        Minecraft client = Minecraft.getInstance();
        if (!(client.gui.screen() instanceof BrowserScreen)) {
            return false;
        }
        // Outside a world this reopens the title screen by itself - vanilla setScreen(null) falls
        // back to it whenever there is no level to return to. The screen's own teardown tells the
        // page it is closed.
        client.gui.setScreen(null);
        return true;
    }

    private static void closeBrowserQuietly(MCEFBrowser browser) {
        if (browser == null) {
            return;
        }
        try {
            browser.close();
        } catch (Throwable t) {
            LOGGER.debug("Browser was already closed by CEF's shutdown.", t);
        }
    }

    static boolean isOurBrowser(org.cef.browser.CefBrowser candidate) {
        return isUiBrowser(candidate) || isOverlayBrowser(candidate);
    }

    static boolean isUiBrowser(org.cef.browser.CefBrowser candidate) {
        return candidate != null && candidate == uiBrowser;
    }

    static boolean isOverlayBrowser(org.cef.browser.CefBrowser candidate) {
        return candidate != null && candidate == overlayBrowser;
    }

    private static void activatePlatform() {
        if (platformShown) {
            return;
        }
        platformShown = true;
        LOGGER.info("Platform screen opened.");
        notifyPlatformOpen(true);
    }

    /**
     * Idempotent: the screen's own teardown and every path that closes it land here. Purely a
     * page-side affair now (sounds, refetches) - what is painted over the world is decided by
     * the mod alone, and the UI browser's texture simply is not.
     */
    static void deactivatePlatform() {
        if (!platformShown) {
            return;
        }
        platformShown = false;
        LOGGER.info("Platform screen closed.");
        notifyPlatformOpen(false);
    }

    /**
     * Tells the platform page whether its screen is open - it gates the music loop and refreshes
     * stale data on open. Fire-and-forget, reasserted once a second for pages that reloaded.
     */
    private static void notifyPlatformOpen(boolean open) {
        if (uiBrowser == null) {
            return;
        }
        uiBrowser.executeJavaScript(
                "(function(){if(typeof window.__ccSetPlatformOpen==='function')"
                        + "{window.__ccSetPlatformOpen(" + open + ");}})();",
                uiBrowser.getURL(),
                0
        );
    }

    private static final int REASSERT_INTERVAL_TICKS = 20;

    private static int ticksSinceReassert = 0;

    private static void tickPageStateReassert() {
        if (++ticksSinceReassert < REASSERT_INTERVAL_TICKS) {
            return;
        }
        ticksSinceReassert = 0;
        notifyPlatformOpen(platformShown);
    }

    static boolean matchesBrowserKey(KeyEvent event) {
        return browserKey != null && !browserKey.isUnbound() && browserKey.matches(event);
    }

    private static void onBrowserBackendReady() {
        BrowserPageBridge.register();
        BrowserClientFlag.register();
        BrowserTextInputTracker.register();
        BrowserCrashGuard.register();
        registerZoomLoadHandler();
        // Registered before the first browser exists, so even a front-end that is already
        // down when the game starts never gets to paint Chromium's error page.
        BrowserLoadGuard.register();
        ensureBrowsers();
        LOGGER.info("MCEF initialized (accelerated paint: {}, device scale: {}). Press B to open the browser.",
                McefBootstrap.isAcceleratedPaint(), uiBrowser.deviceScale());
    }

    private static void ensureBrowsers() {
        if (uiBrowser == null) {
            platformShown = false;
            // Boots straight on the platform route, permanently expanded: the very first open is
            // as instant as every later one, and state (route, scroll, forms) survives closes.
            uiBrowser = createBrowser(platformBootUrl());
        }
        if (overlayBrowser == null) {
            // Same frame path as the platform: one GPU/CPU switch for both layers, never a
            // half-and-half state. A driver that has trouble with GPU frames has it in both, so a
            // player who sees notifications freeze or vanish flips the same toggle that fixes the
            // platform.
            overlayBrowser = createBrowser(overlayBootUrl());
        }
    }

    /**
     * Which copy of the front-end the pages run on. The site's service worker (sw.js there) keeps
     * a full copy and downloads a fresh one only when a page opens with an id it has not met yet.
     * The id changes on a game launch and on the player's request (hardReloadBrowser), nowhere
     * else: reloads, retries and recreated browsers repeat the current one and cost no download.
     */
    private static String frontendCopyId = "launch." + System.currentTimeMillis();

    /** The URL a browser retries or falls back to - the load guard's target. */
    static String bootUrl(MCEFBrowser browser) {
        return isOverlayBrowser(browser) ? overlayBootUrl() : platformBootUrl();
    }

    private static String platformBootUrl() {
        return withClientParams(CybercoreConfig.getBaseUrl() + ITEMS_PATH) + "&ccRole=platform";
    }

    private static String overlayBootUrl() {
        return withClientParams(CybercoreConfig.getBaseUrl() + NOTHING_PATH) + "&ccRole=overlay";
    }

    static void reloadWithNewBaseUrl() {
        recreateBrowsers();
    }

    /** Full teardown and boot of fresh browsers - for changes fixed at creation time. */
    private static void recreateBrowsers() {
        // An open screen holds a reference to the browser we are about to close.
        closePlatformScreen();
        closeBrowserQuietly(uiBrowser);
        closeBrowserQuietly(overlayBrowser);
        uiBrowser = null;
        overlayBrowser = null;
        BrowserLoadGuard.reset();
        BrowserTextInputTracker.reset();
        BrowserToastRects.reset();
        ensureBrowsers();
    }

    /**
     * The GPU/CPU frame choice from the site's settings (see BrowserPageBridge). The path is fixed
     * at browser creation, so a change means recreating both - unless this machine runs on software
     * frames either way, as macOS does.
     */
    static void applyGpuFrames(boolean enabled) {
        if (enabled == CybercoreConfig.isAcceleratedPaintAllowed()) {
            return;
        }
        CybercoreConfig.setAcceleratedPaintAllowed(enabled);
        boolean before = McefBootstrap.isAcceleratedPaint();
        McefBootstrap.reapplyAccelerationSupport();
        if (McefBootstrap.isAcceleratedPaint() != before) {
            LOGGER.info("GPU-shared frames switched {} from the site settings - recreating browsers.",
                    enabled ? "on" : "off");
            recreateBrowsers();
        }
    }

    // ---- Toast hit-testing --------------------------------------------------------------------
    //
    // The overlay page reports the live bounding boxes of its toasts (BrowserToastRects) in
    // its own client coordinates. A click inside any of them belongs to a toast; everything else
    // belongs to whatever is underneath.

    /** True while the cursor sits on a toast with no browser screen open - see onCursorMove. */
    private static boolean toastHovered = false;

    /**
     * Hover, fed by the raw cursor motion event (see MouseHandlerMixin) instead of the screen's
     * own {@code mouseMoved}, which the game only delivers once a frame and only while it counts
     * the window as active.
     *
     * <p>Coordinates arrive in window pixels; the browsers work in framebuffer pixels, and the two
     * differ on every HiDPI setup.
     */
    public static void onCursorMove(long windowHandle, double windowX, double windowY) {
        Minecraft client = Minecraft.getInstance();
        Window window = client.getWindow();
        if (window == null || windowHandle != window.handle()) {
            return;
        }
        // A grabbed cursor is the player looking around, not pointing at anything.
        if (client.mouseHandler.isMouseGrabbed()) {
            clearToastHover();
            return;
        }

        int fbX = (int) (windowX * window.getWidth() / Math.max(1, window.getScreenWidth()));
        int fbY = (int) (windowY * window.getHeight() / Math.max(1, window.getScreenHeight()));

        if (client.gui.screen() instanceof BrowserScreen screen) {
            // The screen routes between both layers itself, hover state included.
            toastHovered = false;
            screen.cursorMoved(fbX, fbY);
            return;
        }

        // Any other screen: the platform is not on display, so the only thing under the cursor
        // that can react is a toast.
        CybercoreBrowser overlay = overlayBrowser;
        if (overlay == null) {
            return;
        }
        boolean onToast = isToastAtFb(fbX, fbY);
        if (onToast) {
            overlay.sendMouseMove(fbX, fbY);
            toastHovered = true;
        } else if (toastHovered) {
            clearToastHover();
        }
    }

    /**
     * Tells the overlay browser the cursor is gone. A hovered toast holds its countdown, so a
     * hover the player has long left behind - the screen closed, the mouse went back to the game -
     * would leave that toast on screen forever.
     */
    static void clearToastHover() {
        if (!toastHovered) {
            return;
        }
        toastHovered = false;
        CybercoreBrowser overlay = overlayBrowser;
        if (overlay != null) {
            overlay.sendMouseMove(BrowserScreen.MOUSE_PARK, BrowserScreen.MOUSE_PARK);
        }
    }

    static boolean isToastAtGui(double guiX, double guiY) {
        return isToastAtFb(toFbX(guiX), toFbY(guiY));
    }

    static boolean isToastAtFb(int fbX, int fbY) {
        double scale = pageScale();
        return overlayBrowser != null
                && BrowserToastRects.hit((int) Math.round(fbX / scale), (int) Math.round(fbY / scale));
    }

    // GUI units to framebuffer pixels, by the ratio the game itself went the other way with. The
    // GUI scale alone is not it: the GUI size is rounded up to whole units (see BrowserPainter).

    static int toFbX(double guiX) {
        Window window = Minecraft.getInstance().getWindow();
        return (int) (guiX * window.getWidth() / window.getGuiScaledWidth());
    }

    static int toFbY(double guiY) {
        Window window = Minecraft.getInstance().getWindow();
        return (int) (guiY * window.getHeight() / window.getGuiScaledHeight());
    }

    /** CEF's own ceiling for the windowless frame rate. */
    private static final int MAX_BROWSER_FPS = 240;

    /**
     * The CPU path's ceiling. Every software frame is a full readback + copy + texture upload on
     * the render thread (~15 MB at 1440p); chasing a 180 Hz monitor there starves the game and
     * delivers jittery frames - a steady 60 both feels smoother and costs a third of the work.
     * The GPU path hands frames over as handles and can afford the full refresh rate.
     */
    private static final int SOFTWARE_MAX_FPS = 60;

    /** Used until SDL reports a real refresh rate for the current monitor. */
    private static final int FALLBACK_BROWSER_FPS = 60;

    private static int lastAppliedFrameRate;

    /**
     * One tempo for both browsers - they share the frame path, so they share its ceiling. On the
     * CPU path that ceiling is what keeps the game alive: a full-screen readback chasing a 180 Hz
     * monitor costs ~15 MB per frame at 1440p on the render thread.
     */
    private static int frameRateFor(boolean acceleratedFrames) {
        int pathCap = acceleratedFrames ? MAX_BROWSER_FPS : SOFTWARE_MAX_FPS;
        int refreshRate = monitorRefreshRate();
        if (refreshRate <= 0) {
            return Math.min(FALLBACK_BROWSER_FPS, pathCap);
        }
        return Math.min(refreshRate, pathCap);
    }

    /** Rounded, since the usual 59.94 Hz is a 60 Hz monitor; 0 while the monitor is unknown. */
    private static int monitorRefreshRate() {
        Monitor monitor = Minecraft.getInstance().getWindow().findBestMonitor();
        return monitor == null ? 0 : Math.round(monitor.currentMode().getRefreshRate());
    }

    /** Reapplies only when the window lands on a monitor with a different refresh rate. */
    private static void syncBrowserFrameRate() {
        if (uiBrowser == null) {
            return;
        }
        int target = frameRateFor(uiBrowser.isAcceleratedFrames());
        if (target != lastAppliedFrameRate) {
            uiBrowser.setWindowlessFrameRate(target);
            if (overlayBrowser != null) {
                overlayBrowser.setWindowlessFrameRate(target);
            }
            lastAppliedFrameRate = target;
        }
    }

    // ---- Scale --------------------------------------------------------------------------------

    /** Physical pixels per logical one on the display the window is on. */
    private static float contentScale = 1f;

    private static void refreshContentScale() {
        // Zero is how SDL reports a failure here; the last known scale is the better guess.
        float scale = SDLVideo.SDL_GetWindowDisplayScale(Minecraft.getInstance().getWindow().handle());
        if (scale > 0f) {
            contentScale = scale;
        }
    }

    /** Framebuffer pixels per CSS pixel: the display's scale times the player's own multiplier. */
    private static double pageScale() {
        return contentScale * CybercoreConfig.getBrowserScalePercent() / 100.0;
    }

    /** NaN while the zoom the pages actually have is unknown. */
    private static double lastAppliedZoom = Double.NaN;

    /**
     * Page zoom carries whatever part of the page scale the browser's fixed device scale does not:
     * the player's multiplier, and the display's scale where the browser runs at 1 or was created
     * on another display. It is exactly what ctrl+/- does in a desktop browser - the layout
     * rescales, hit-testing follows, and the raster keeps the window's own resolution.
     */
    private static void syncBrowserZoom() {
        if (uiBrowser == null) {
            return;
        }
        double zoom = Math.log(pageScale() / uiBrowser.deviceScale()) / Math.log(1.2);
        if (!(Math.abs(zoom - lastAppliedZoom) <= 0.001)) {
            uiBrowser.setZoomLevel(zoom);
            if (overlayBrowser != null) {
                overlayBrowser.setZoomLevel(zoom);
            }
            lastAppliedZoom = zoom;
            LOGGER.info("Browser zoom applied: {} (display scale {}, device scale {}, player's {}%).",
                    String.format("%.2f", zoom), contentScale, uiBrowser.deviceScale(),
                    CybercoreConfig.getBrowserScalePercent());
        }
    }

    /**
     * Chromium keeps zoom per site and picks one by itself on every load, so after a load the next
     * tick applies ours again, whatever it was.
     */
    private static void registerZoomLoadHandler() {
        MCEF.INSTANCE.getClient().addLoadHandler(new org.cef.handler.CefLoadHandlerAdapter() {
            @Override
            public void onLoadEnd(org.cef.browser.CefBrowser cefBrowser,
                                  org.cef.browser.CefFrame frame, int httpStatusCode) {
                if (isOurBrowser(cefBrowser) && frame.isMain()) {
                    lastAppliedZoom = Double.NaN;
                }
            }
        });
    }

    /** Reopens the current page under the new copy id; the player stays where they were. */
    private static final String REOPEN_ON_FRESH_COPY_JS =
            "(function(){var u=new URL(location.href);u.searchParams.set('ccRefresh','%s');"
            + "location.replace(u.href);})();";

    /** Ordinary reload of both pages, on the copy of the front-end they already have. */
    static void reloadBrowser() {
        reloadOne(uiBrowser, false);
        reloadOne(overlayBrowser, false);
    }

    /**
     * Downloads the whole front-end anew and reopens both pages on it. Until it is there the old
     * pages stay up, and without a connection they come back on the copy they had.
     */
    static void hardReloadBrowser() {
        frontendCopyId = "manual." + System.currentTimeMillis();
        reloadOne(uiBrowser, true);
        reloadOne(overlayBrowser, true);
    }

    private static void reloadOne(CybercoreBrowser browser, boolean hard) {
        if (browser == null) {
            return;
        }
        if (BrowserLoadGuard.isParked(browser)) {
            BrowserLoadGuard.loadNow(browser, bootUrl(browser));
            return;
        }
        if (hard) {
            browser.executeJavaScript(
                    REOPEN_ON_FRESH_COPY_JS.formatted(frontendCopyId), browser.getURL(), 0);
        } else {
            browser.reload();
        }
    }

    /**
     * Built by hand instead of MCEF.createBrowser, which hardwires the base class: ours is the same
     * browser plus HiDPI and richer wheel input.
     */
    private static CybercoreBrowser createBrowser(String url) {
        // shared_texture is only requested when the platform probe accepted it - CEF ignores an
        // unsupported request silently.
        boolean acceleratedFrames = McefBootstrap.isAcceleratedPaint();
        int frameRate = frameRateFor(acceleratedFrames);
        // Read now, not on the next tick: CEF comes up before the first one, and the device scale
        // cannot be corrected later (see CybercoreBrowser).
        refreshContentScale();
        // A real device scale only where it is proven to work, macOS software rendering. Windows
        // software was seen laying pages out in raw framebuffer pixels regardless of the reported
        // factor, and MCEF drops accelerated frames whose size is not the view's own. Everyone else
        // runs at 1, with the display's scale in the page zoom.
        boolean realDeviceScale = !acceleratedFrames && MCEFPlatform.getPlatform().isMacOS();
        CybercoreBrowser b = new CybercoreBrowser(
                MCEF.INSTANCE.getClient(),
                url,
                true,
                new MCEFBrowserSettings(frameRate, acceleratedFrames),
                acceleratedFrames,
                realDeviceScale ? contentScale : 1f
        );
        b.setCloseAllowed();
        McefBootstrap.trackBrowser(b);
        b.createImmediately();
        lastAppliedFrameRate = frameRate;
        return b;
    }

    private static String withClientParams(String url) {
        String separator = url.contains("?") ? "&" : "?";
        return url + separator + "isMCEFcliendMod=true&ccRefresh=" + frontendCopyId;
    }

}

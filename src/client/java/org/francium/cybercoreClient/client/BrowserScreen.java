package org.francium.cybercoreClient.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.ccbluex.liquidbounce.mcef.cef.MCEFBrowser;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.lang.reflect.Field;

public class BrowserScreen extends Screen {

    private static final int MOUSE_BUTTON_BITS = 16 | 32 | 64;
    private static final Field BTN_MASK_FIELD = resolveBtnMaskField();

    private static Field resolveBtnMaskField() {
        try {
            Field f = MCEFBrowser.class.getDeclaredField("btnMask");
            f.setAccessible(true);
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    private final CybercoreBrowser browser;

    private boolean swallowNextChar = false;

    private boolean forwardedBrowserKey = false;

    // ---- Toast-aware mouse routing -----------------------------------------------------------
    //
    // Toasts are painted by the overlay browser on top of this screen, so the cursor must talk
    // to whichever layer it is actually over: hover and clicks inside a toast's reported box go
    // to the overlay browser, everything else to the platform. On every handoff the abandoned
    // browser gets one far-offscreen move so its hover state clears - otherwise a button under
    // a toast would stay lit while the player hovers the toast above it.

    /** Far offscreen: Chromium treats it as "the pointer left the page". */
    static final int MOUSE_PARK = -10_000;

    private CybercoreBrowser hoverTarget;

    private CybercoreBrowser pressTarget;

    private CybercoreBrowser retargetFb(int fbX, int fbY) {
        CybercoreBrowser overlay = CybercoreClientClient.overlayBrowser;
        CybercoreBrowser target =
                overlay != null && CybercoreClientClient.isToastAtFb(fbX, fbY) ? overlay : browser;
        if (hoverTarget != null && hoverTarget != target) {
            hoverTarget.sendMouseMove(MOUSE_PARK, MOUSE_PARK);
        }
        hoverTarget = target;
        return target;
    }

    private CybercoreBrowser retarget(double guiX, double guiY) {
        return retargetFb(toBrowserX(guiX), toBrowserY(guiY));
    }

    /**
     * Cursor movement, in framebuffer pixels, straight from the motion event (see
     * MouseHandlerMixin) - the game's own per-frame delivery is not dependable enough for hover.
     * While a button is held the move follows the press, drag semantics rather than hover.
     */
    void cursorMoved(int fbX, int fbY) {
        CybercoreBrowser target = pressTarget != null ? pressTarget : retargetFb(fbX, fbY);
        target.sendMouseMove(fbX, fbY);
    }

    public BrowserScreen(CybercoreBrowser browser) {
        super(Component.translatable("gui.cybercore.browser.title"));
        this.browser = browser;
    }

    @Override
    protected void init() {
        var window = minecraft.getWindow();
        browser.resize(Math.max(1, window.getWidth()), Math.max(1, window.getHeight()));

        BrowserTextInputTracker.install(browser);

        browser.setFocus(true);

        // SDL raises character events only while text input is on, and the game turns it on just for
        // its own text fields. The game turns it off again itself when the screen goes away.
        minecraft.textInputManager().startTextInput(this);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        Identifier texture = BrowserTexture.resolve(browser);
        if (texture != null) {
            g.blit(BrowserPipelines.forBrowser(browser), texture, 0, 0, 0f, 0f, width, height, width, height);
        }
    }

    private int toBrowserX(double guiX) {
        return (int) (guiX * minecraft.getWindow().getGuiScale());
    }

    private int toBrowserY(double guiY) {
        return (int) (guiY * minecraft.getWindow().getGuiScale());
    }

    private void setKeyboardModifiers(int sdlModifiers) {
        if (BTN_MASK_FIELD == null) {
            return;
        }
        try {
            int current = BTN_MASK_FIELD.getInt(browser);
            int updated = (current & MOUSE_BUTTON_BITS) | SdlModifiers.forCef(sdlModifiers);
            BTN_MASK_FIELD.setInt(browser, updated);
        } catch (IllegalAccessException ignored) {
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isFocused) {
        setKeyboardModifiers(event.modifiers());
        pressTarget = retarget(event.x(), event.y());
        pressTarget.sendMousePress(toBrowserX(event.x()), toBrowserY(event.y()), event.button());
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        setKeyboardModifiers(event.modifiers());
        // Capture semantics: the release belongs to whoever got the press, wherever the cursor
        // has drifted meanwhile - exactly how a browser treats a drag out of an element.
        CybercoreBrowser target = pressTarget != null ? pressTarget : retarget(event.x(), event.y());
        pressTarget = null;
        target.sendMouseRelease(toBrowserX(event.x()), toBrowserY(event.y()), event.button());
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        // The movement itself already went through cursorMoved; this is only here to keep the
        // modifier mask current and to tell the game the drag was consumed.
        setKeyboardModifiers(event.modifiers());
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        // Both axes and the live modifiers: two-finger horizontal panning arrives as scrollX, and
        // touchpad pinch-zoom arrives as ctrl+wheel - dropping either kills the gesture. Queried
        // from SDL directly because the scroll event itself carries no modifier state, and
        // Minecraft's own helpers remap ctrl to cmd on macOS, which the page must not see.
        browser.sendMouseWheel(toBrowserX(mouseX), toBrowserY(mouseY),
                scrollX, scrollY, SdlModifiers.currentForCef());
        return true;
    }

    private boolean closesBrowser(KeyEvent event) {
        return CybercoreClientClient.matchesBrowserKey(event) && !BrowserTextInputTracker.isTextInputFocused();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (closesBrowser(event)) {
            swallowNextChar = true;
            onClose();
            return true;
        }
        swallowNextChar = false;
        forwardedBrowserKey = CybercoreClientClient.matchesBrowserKey(event);
        // Escape is normally the page's call (see BrowserEscapeBridge); on the blank fallback page
        // there is no app to ask.
        if (event.isEscape() && BrowserLoadGuard.isParked(browser)) {
            onClose();
            return true;
        }
        // Not forwarded: ours also retries the real site when parked on the blank fallback page.
        // Plain F5 is an ordinary reload, so only changed chunks are fetched; ctrl+F5 wipes the
        // browser-side cache first.
        if (event.key() == InputConstants.KEY_F5) {
            if (event.hasControlDown()) {
                CybercoreClientClient.hardReloadBrowser();
            } else {
                CybercoreClientClient.reloadBrowser();
            }
            return true;
        }
        if (browser.runEditShortcut(event)) {
            return true;
        }
        browser.sendKeyPress(event.key(), event.keycode(), SdlModifiers.forCef(event.modifiers()));
        sendEnterAsCharacter(event);
        return true;
    }

    /**
     * Chromium inserts a line break on the character event, and SDL raises no text input event
     * for Enter - so Minecraft never calls {@code charTyped} for it and CEF only saw the key-down.
     * Single-line inputs drop the carriage return themselves, so this needs no multiline check.
     */
    private void sendEnterAsCharacter(KeyEvent event) {
        if (event.isConfirmation()) {
            browser.sendEnterTyped(SdlModifiers.forCef(event.modifiers()));
        }
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        if (CybercoreClientClient.matchesBrowserKey(event) && !forwardedBrowserKey) {
            return true;
        }
        forwardedBrowserKey = false;
        browser.sendKeyRelease(event.key(), event.keycode(), SdlModifiers.forCef(event.modifiers()));
        return true;
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (swallowNextChar) {
            swallowNextChar = false;
            return true;
        }
        int cp = event.codepoint();
        if (cp < Character.MIN_SUPPLEMENTARY_CODE_POINT) {
            browser.sendKeyTyped(cp);
        }
        return true;
    }

    /**
     * Teardown, not in {@code onClose()}: that only fires when a screen closes itself, while dying,
     * being kicked or a server-opened container all replace the screen through {@code setScreen},
     * which calls this and nothing else.
     */
    @Override
    public void removed() {
        browser.setFocus(false);
        // The cursor is leaving both layers: a toast left hovered would hold its countdown for
        // good, and the platform would reopen with whatever was lit under the cursor still lit.
        if (hoverTarget != null) {
            hoverTarget.sendMouseMove(MOUSE_PARK, MOUSE_PARK);
            hoverTarget = null;
        }
        pressTarget = null;
        CybercoreClientClient.deactivatePlatform();
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}

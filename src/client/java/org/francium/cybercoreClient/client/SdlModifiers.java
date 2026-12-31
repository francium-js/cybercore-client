package org.francium.cybercoreClient.client;

import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLKeycode;

/**
 * SDL keyboard modifiers in a form that is safe to hand to CEF.
 *
 * <p>JCEF packs modifiers and held mouse buttons into one int, and SDL's left ctrl (0x40) is the
 * very bit JCEF reads as "right mouse button held" - passed through raw, every ctrl+click and
 * ctrl+wheel would arrive as a right-button drag. SDL has separate bits for the left and the right
 * key while JCEF only asks whether either is down, so each modifier is folded into the one of its
 * two bits that stays clear of the mouse buttons.
 */
final class SdlModifiers {

    static final int SHIFT = SDLKeycode.SDL_KMOD_LSHIFT;
    private static final int CONTROL = SDLKeycode.SDL_KMOD_RCTRL;
    private static final int ALT = SDLKeycode.SDL_KMOD_LALT;
    private static final int SUPER = SDLKeycode.SDL_KMOD_LGUI;
    private static final int LOCKS = InputConstants.MOD_CAPS_LOCK | InputConstants.MOD_NUM_LOCK;

    private SdlModifiers() {
    }

    static int forCef(int sdlModifiers) {
        int result = sdlModifiers & LOCKS;
        if ((sdlModifiers & InputConstants.MOD_SHIFT) != 0) {
            result |= SHIFT;
        }
        if ((sdlModifiers & InputConstants.MOD_CONTROL) != 0) {
            result |= CONTROL;
        }
        if ((sdlModifiers & InputConstants.MOD_ALT) != 0) {
            result |= ALT;
        }
        if ((sdlModifiers & InputConstants.MOD_SUPER) != 0) {
            result |= SUPER;
        }
        return result;
    }

    /** What is held right now, for the events that carry no modifier state of their own. */
    static int currentForCef() {
        return forCef(SDLKeyboard.SDL_GetModState());
    }
}

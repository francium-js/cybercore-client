package org.francium.cybercoreClient.client;

import java.util.ArrayList;
import java.util.List;

/**
 * Live toast bounding boxes from the overlay page - the click router's map.
 *
 * <p>The overlay page reports "x,y,w,h;x,y,w,h" (client coordinates, integers, empty when
 * there are no toasts) on every change. A click landing inside any of them belongs to
 * the toast layer; everything else falls through to whatever the player sees underneath.
 */
final class BrowserToastRects {

    /** A little slack around each toast: sloppy clicks near the border still count as "on it". */
    private static final int HIT_PADDING = 2;

    private static volatile int[][] rects = new int[0][];

    private BrowserToastRects() {
    }

    static void accept(String payload) {
        rects = parse(payload);
    }

    static void reset() {
        rects = new int[0][];
    }

    static boolean hit(int x, int y) {
        for (int[] rect : rects) {
            if (x >= rect[0] - HIT_PADDING && x <= rect[0] + rect[2] + HIT_PADDING
                    && y >= rect[1] - HIT_PADDING && y <= rect[1] + rect[3] + HIT_PADDING) {
                return true;
            }
        }
        return false;
    }

    private static int[][] parse(String payload) {
        if (payload.isBlank()) {
            return new int[0][];
        }
        List<int[]> parsed = new ArrayList<>();
        for (String part : payload.split(";")) {
            String[] numbers = part.split(",");
            if (numbers.length != 4) {
                continue;
            }
            try {
                parsed.add(new int[]{
                        Integer.parseInt(numbers[0].trim()),
                        Integer.parseInt(numbers[1].trim()),
                        Integer.parseInt(numbers[2].trim()),
                        Integer.parseInt(numbers[3].trim())});
            } catch (NumberFormatException ignored) {
                // A malformed rect is dropped; the rest of the report stays usable.
            }
        }
        return parsed.toArray(new int[0][]);
    }
}

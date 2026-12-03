package com.sea.quicklog;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PagerGesturePolicyTest {

    private static boolean swipe(float downX, float x, boolean blocked) {
        return PagerGesturePolicy.shouldIntercept(
                downX, 200f, x, 205f, 24f, blocked
        );
    }

    @Test
    public void fullScreenCenterCanSwipeLeft() {
        assertTrue(swipe(540f, 300f, false));
    }

    @Test
    public void fullScreenCenterCanSwipeRight() {
        assertTrue(swipe(540f, 780f, false));
    }

    @Test
    public void verticalMovementDoesNotChangePage() {
        assertFalse(PagerGesturePolicy.shouldIntercept(
                540f, 200f, 560f, 320f, 24f, false
        ));
    }

    @Test
    public void tinyMovementDoesNotChangePage() {
        assertFalse(swipe(540f, 555f, false));
    }

    @Test
    public void floatingButtonAreaStillBelongsToButton() {
        assertFalse(swipe(1000f, 700f, true));
    }
}

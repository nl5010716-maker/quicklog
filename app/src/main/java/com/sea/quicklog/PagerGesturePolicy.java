package com.sea.quicklog;

/** 主页翻页手势的纯判断逻辑，方便在没有 Android 设备时做回归测试。 */
public final class PagerGesturePolicy {

    private PagerGesturePolicy() {}

    public static boolean shouldIntercept(
            float downX,
            float downY,
            float x,
            float y,
            float touchSlop,
            boolean blocked
    ) {
        float dx = x - downX;
        float dy = y - downY;
        return !blocked
                && Math.abs(dx) > touchSlop
                && Math.abs(dx) > Math.abs(dy);
    }
}

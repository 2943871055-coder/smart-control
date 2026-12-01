package com.campus.plug;

import android.view.animation.Interpolator;

/**
 * 三次贝塞尔缓动（等价于 API21 的 PathInterpolator）。
 * 4.4 没有 PathInterpolator，这里按 x 用牛顿迭代反解 t，再取 y。
 */
public class Ease implements Interpolator {

    private final float x1, y1, x2, y2;

    public Ease(float x1, float y1, float x2, float y2) {
        this.x1 = x1;
        this.y1 = y1;
        this.x2 = x2;
        this.y2 = y2;
    }

    private static float bez(float t, float p1, float p2) {
        float u = 1f - t;
        return 3f * u * u * t * p1 + 3f * u * t * t * p2 + t * t * t;
    }

    private static float bezSlope(float t, float p1, float p2) {
        float u = 1f - t;
        return 3f * u * u * p1 + 6f * u * t * (p2 - p1) + 3f * t * t * (1f - p2);
    }

    @Override
    public float getInterpolation(float input) {
        if (input <= 0f) return 0f;
        if (input >= 1f) return 1f;
        float t = input;
        for (int i = 0; i < 8; i++) {
            float x = bez(t, x1, x2) - input;
            if (Math.abs(x) < 1e-4f) break;
            float d = bezSlope(t, x1, x2);
            if (Math.abs(d) < 1e-6f) break;
            t -= x / d;
            if (t < 0f) t = 0f; else if (t > 1f) t = 1f;
        }
        return bez(t, y1, y2);
    }
}

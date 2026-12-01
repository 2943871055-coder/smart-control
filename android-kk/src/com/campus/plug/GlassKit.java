package com.campus.plug;

import android.graphics.Bitmap;
import android.view.View;
import android.view.ViewGroup;

import com.example.liquidglass.GlassAccessibilityMode;
import com.example.liquidglass.LiquidGlassView;

import java.util.ArrayList;

/**
 * 玻璃层的统一接入口（API19 版）。
 *
 * 原版这里是 QWEA0/Liquid-Glass-Android 的注册表：库用 RenderNode + RuntimeShader
 * 逐帧折射真实背景，要求 Android 13+。4.4 上改为「预模糊壁纸底图」方案：
 * 壁纸在启动时降采样 + 盒式模糊一次，所有玻璃按屏幕坐标从这张底图上取样，
 * 于是玻璃照样是「透过去看到糊掉的壁纸」，只是模糊不再逐帧重算。
 *
 * 注册表本身保留：设置页的开关/雾度还是统一作用到所有玻璃。
 */
public final class GlassKit {

    private static final ArrayList<LiquidGlassView> ALL = new ArrayList<>();
    private static View backdrop = null;
    private static boolean enabled = true;
    private static float frost = 0.035f;

    private static Bitmap frostBmp;   // 1/8，给悬浮栏的渐隐磨砂条用
    private static Bitmap bodyBmp;    // 1/2 分辨率 + 重模糊：玻璃中心
    private static Bitmap edgeBmp;    // 1/2 分辨率 + 轻模糊：玻璃边缘的折射带（糊了就看不出弯折）
    private static int screenW = 1, screenH = 1;

    private GlassKit() { }

    public static void reset(boolean glassOn) {
        ALL.clear();
        backdrop = null;
        enabled = glassOn;
    }

    public static void setBackdrop(View v) {
        backdrop = v;
    }

    public static void setEnabled(boolean on) {
        enabled = on;
        GlassAccessibilityMode m = on ? GlassAccessibilityMode.AUTO
                                      : GlassAccessibilityMode.FORCE_OPAQUE;
        for (LiquidGlassView g : ALL) g.setAccessibilityMode(m);
    }

    public static void setFrost(float blurAmount) {
        frost = blurAmount;
        for (LiquidGlassView g : ALL) g.setBlurAmount(blurAmount);
    }

    public static void setFrostDensity(int level) {
        setFrost(level <= 0 ? 0.012f : level == 1 ? 0.035f : 0.07f);
    }

    static void register(LiquidGlassView g) {
        ALL.add(g);
        g.setBlurAmount(frost);
        g.setAccessibilityMode(enabled ? GlassAccessibilityMode.AUTO
                                       : GlassAccessibilityMode.FORCE_OPAQUE);
    }

    public static void invalidateGroup(ViewGroup col) {
        if (col == null) return;
        for (int i = 0; i < col.getChildCount(); i++) invalidateTree(col.getChildAt(i));
    }

    public static void invalidateTree(View v) {
        if (v == null) return;
        if (v instanceof LiquidGlassView) v.invalidate();
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) invalidateTree(g.getChildAt(i));
        }
    }

    // ------------------------------------------------------------ 毛玻璃底图

    public static boolean isLightTheme() { return Look.isLight(); }

    public static int screenWidth() { return screenW; }
    public static int screenHeight() { return screenH; }

    public static Bitmap frost() { return frostBmp; }

    /** 玻璃中心的取样源：半分辨率 + 重模糊 */
    public static Bitmap bodyBitmap() { return bodyBmp; }

    /** 玻璃边缘折射带的取样源：半分辨率 + 轻模糊（保留细节才看得出光学弯折） */
    public static Bitmap edgeBitmap() { return edgeBmp; }

    /** 壁纸换了就重建两张底图，并让所有玻璃重算 */
    public static void setFrost(Bitmap wall, int w, int h) {
        screenW = Math.max(1, w);
        screenH = Math.max(1, h);
        Bitmap oldFrost = frostBmp, oldBody = bodyBmp, oldEdge = edgeBmp;
        frostBmp = wall == null ? null : buildFrost(wall, 8, 4, 3);
        bodyBmp = wall == null ? null : buildFrost(wall, 2, 3, 3);
        edgeBmp = wall == null ? null : buildFrost(wall, 2, 1, 1);
        if (oldFrost != null && oldFrost != frostBmp && !oldFrost.isRecycled()) {
            try { oldFrost.recycle(); } catch (Throwable ignored) { }
        }
        if (oldBody != null && oldBody != bodyBmp && !oldBody.isRecycled()) {
            try { oldBody.recycle(); } catch (Throwable ignored) { }
        }
        if (oldEdge != null && oldEdge != edgeBmp && !oldEdge.isRecycled()) {
            try { oldEdge.recycle(); } catch (Throwable ignored) { }
        }
        for (LiquidGlassView g : ALL) g.invalidateGlass();
    }

    private static Bitmap buildFrost(Bitmap wall, int scale, int radius, int passes) {
        try {
            int w = Math.max(1, wall.getWidth() / scale);
            int h = Math.max(1, wall.getHeight() / scale);
            Bitmap small = Bitmap.createScaledBitmap(wall, w, h, true);
            int[] px = new int[w * h];
            small.getPixels(px, 0, w, 0, 0, w, h);
            for (int pass = 0; pass < passes; pass++) blur(px, w, h, radius);
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setPixels(px, 0, w, 0, 0, w, h);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    // sRGB ↔ 线性光 查表：直接在 sRGB 上做平均会把亮部压暗（gamma 平均问题），
    // 一块糊过的壁纸看着就比原图"黑一截"，玻璃自然发黑。
    private static final int[] LIN = new int[256];
    private static final int[] SRGB = new int[4096];

    static {
        for (int i = 0; i < 256; i++) {
            LIN[i] = (int) (Math.pow(i / 255.0, 2.2) * 65535.0);
        }
        for (int i = 0; i < 4096; i++) {
            int v = (int) Math.round(Math.pow((i * 16) / 65535.0, 1 / 2.2) * 255.0);
            // 再补 5% 亮度：玻璃不该比壁纸暗
            v = v * 105 / 100;
            SRGB[i] = v > 255 ? 255 : v;
        }
    }

    /** 横竖各一遍盒式模糊（线性光空间），r 很小，开销可以忽略 */
    private static void blur(int[] px, int w, int h, int r) {
        if (r <= 0) return;
        int[] tmp = new int[px.length];
        int div = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int a = 0, rr = 0, g = 0, b = 0;
                for (int k = -r; k <= r; k++) {
                    int xx = x + k;
                    if (xx < 0) xx = 0; else if (xx >= w) xx = w - 1;
                    int p = px[row + xx];
                    a += (p >>> 24);
                    rr += LIN[(p >> 16) & 0xFF];
                    g += LIN[(p >> 8) & 0xFF];
                    b += LIN[p & 0xFF];
                }
                tmp[row + x] = ((a / div) << 24)
                        | (SRGB[(rr / div) >> 4] << 16)
                        | (SRGB[(g / div) >> 4] << 8)
                        | SRGB[(b / div) >> 4];
            }
        }
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                int a = 0, rr = 0, g = 0, b = 0;
                for (int k = -r; k <= r; k++) {
                    int yy = y + k;
                    if (yy < 0) yy = 0; else if (yy >= h) yy = h - 1;
                    int p = tmp[yy * w + x];
                    a += (p >>> 24);
                    rr += LIN[(p >> 16) & 0xFF];
                    g += LIN[(p >> 8) & 0xFF];
                    b += LIN[p & 0xFF];
                }
                px[y * w + x] = ((a / div) << 24)
                        | (SRGB[(rr / div) >> 4] << 16)
                        | (SRGB[(g / div) >> 4] << 8)
                        | SRGB[(b / div) >> 4];
            }
        }
    }
}

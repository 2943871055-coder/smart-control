package com.campus.plug;

import android.graphics.Bitmap;

/** 全局明暗主题：按壁纸整体亮度自动切换黑/白文字与图标（类似系统时钟自适配）。 */
public class Look {

    private static boolean light = false;   // true = 亮色壁纸，使用深色文字
    private static int forced = 0;          // 0 自动 / 1 浅色字 / 2 深色字（设置页手动指定）

    public static void apply(boolean lightTheme) { light = lightTheme; }

    /** 手动指定字体颜色：自动以外的模式直接压过亮度判定 */
    public static void setForced(int mode) { forced = mode; }

    public static int forced() { return forced; }

    public static boolean isLight() {
        if (forced == 1) return false;   // 强制浅色字 → 走深色主题
        if (forced == 2) return true;    // 强制深色字 → 走亮色主题
        return light;
    }

    public static int text()      { return isLight() ? 0xFF0B0F14 : 0xFFF5F7FA; }
    public static int sub()       { return isLight() ? 0x99000000 : 0xB3FFFFFF; }
    public static int tertiary()  { return isLight() ? 0x59000000 : 0x66FFFFFF; }
    public static int hair()      { return isLight() ? 0x26000000 : 0x38FFFFFF; }
    public static int accent()    { return isLight() ? 0xFF0B7A3B : 0xFF30D158; }
    public static int danger()    { return isLight() ? 0xFFB3261E : 0xFFFF453A; }
    public static int warn()      { return isLight() ? 0xFF9A5B00 : 0xFFFF9F0A; }
    public static int blue()      { return isLight() ? 0xFF0A58C9 : 0xFF0A84FF; }
    public static int gray()      { return isLight() ? 0x99000000 : 0xFF9AA5B5; }

    /** 主按钮上的文字颜色（深色主题的亮绿配深字，亮色主题的深绿配白字） */
    public static int onAccent()  { return isLight() ? 0xFFFFFFFF : 0xFF06120C; }

    public static int chipFill()  { return isLight() ? 0x12000000 : 0x1AFFFFFF; }
    public static int chipLine()  { return isLight() ? 0x22000000 : 0x30FFFFFF; }
    public static int selectFill(){ return isLight() ? 0x1A000000 : 0x1FFFFFFF; }

    /** 玻璃几乎不染色，保持通透 */
    public static float glassTint() { return 0.02f; }

    /** 给按钮/选中态叠的颜色（在通透玻璃上） */
    public static int accentOverlay() { return isLight() ? 0x3321964A : 0x3330D158; }
    public static int dangerOverlay() { return isLight() ? 0x26D3211C : 0x33FF453A; }

    /** 壁纸平均亮度（0-255），来自 Adaptive 计算 */
    public static void computeFrom(Bitmap bmp) { computeFrom(bmp, true); }

    /**
     * @param glassOn 液态玻璃是否开启。玻璃里有一层提亮，关掉时还有一层奶白，
     *                所以要按「玻璃看上去的亮度」判黑白字，不能只看壁纸。
     */
    public static void computeFrom(Bitmap bmp, boolean glassOn) {
        float lum = Adaptive.averageLuminance(bmp);
        if (!glassOn) lum = lum * 0.55f + 255f * 0.45f;
        else lum = lum * 1.05f;
        // 阈值放到 190：只有接近纯白的壁纸才翻成深色字。
        // 阈值太低（150）时，一张"亮叶+深枝"的花背景会被判成亮底、翻成黑字，
        // 结果压在杂色上反而看不清 —— 这种背景白字（配一点投影）才是清楚的。
        apply(lum > 190f);
    }
}

package com.example.liquidglass;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;

import com.campus.plug.GlassKit;

/**
 * API19 版玻璃，两种形态：
 *
 *  · 液态玻璃开（iOS26 风）：通透玻璃 + 边缘光学折射 + 一道边光。
 *  · 液态玻璃关（iOS7 风）：厚磨砂 + 奶白，就是一块能读字的磨砂板。
 *
 * 实现只有 clipPath + drawBitmap，没有着色器、没有 saveLayer、没有逐像素运算。
 *
 * 为什么不用 BitmapShader：老 GPU 上「shader + 局部矩阵 + 缩放取样」会在画面上留下
 * 一条条横向条纹（同一帧里同一个 shader 被反复改矩阵更严重）。改成直接用
 * drawBitmap(bitmap, srcRect, dstRect) 贴图就完全干净了。
 *
 * 折射：把边框切成 3 条互不重叠的圆环带（Path EVEN_ODD 外框减内框），
 *      每条带从「比卡片更大」的范围取图（1.22 / 1.12 / 1.05 倍）压进这条窄带，
 *      景物在边缘被挤了一下 —— 玻璃边缘的光学畸变。环带不重叠，透明度才不会叠加成实心边。
 *
 * 方法签名与原库一致，MainActivity / GlassCard / Sheet / TabBarView / Ui 零改动。
 */
public class LiquidGlassView extends FrameLayout {

    private static final int BANDS = 3;
    private static final float[] ZOOM = {1.22f, 1.12f, 1.05f};
    /** 玻璃主体不透明度：玻璃里是「同一片景，只是虚了」，不能低于这个值，否则锐利背景透上来会脏 */
    private static final int BODY_ALPHA = 190;
    private static final int BAND_ALPHA = 232;

    private final Path clipPath = new Path();
    private final Path ringPath = new Path();
    private final RectF box = new RectF();
    private final RectF bandRect = new RectF();
    private final Rect srcRect = new Rect();
    private final Rect dstRect = new Rect();
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] loc = new int[2];

    private boolean pathsReady = false;
    private int pathW = -1, pathH = -1;
    private float pathR = -1, pathBevel = -1;
    private final Path[] bandPaths = new Path[BANDS + 1];

    private Shader rimShader;
    private int rimW = -1, rimH = -1;

    private float cornerRadius;
    private float bevelWidth;
    private float refractionHeight;
    private float dispersion;
    private float pressScale = 1f;
    private float frostAmount = 0.035f;
    private int tintColor = 0xFFFFFF;
    private float tintAlpha = 0f;
    private boolean opaque = false;
    private boolean pressEffect = false;

    public LiquidGlassView(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        cornerRadius = 22f * d;
        bevelWidth = 20f * d;
        refractionHeight = 30f * d;
        dispersion = 0.08f;
        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);
        for (int i = 0; i <= BANDS; i++) bandPaths[i] = new Path();
        rimPaint.setStyle(Paint.Style.STROKE);
        linePaint.setStyle(Paint.Style.STROKE);
    }

    // ---------------------------------------------------------------- 原库 API
    public void setCornerRadius(float px) { cornerRadius = px; pathsReady = false; invalidate(); }
    public void setBevelWidth(float px) { bevelWidth = px; pathsReady = false; invalidate(); }
    public void setRefractionHeight(float px) { refractionHeight = px; invalidate(); }
    public void setDispersionStrength(float v) { dispersion = v; invalidate(); }
    public void setEnableSensorHighlight(boolean on) { }
    public void setEnableAdaptiveTint(boolean on) { }
    public void setEnableDynamicBackground(boolean on) { }
    public void setAdaptiveLensScale(boolean on) { }
    public void setCollectFrameStats(boolean on) { }
    public void setEnableShadow(boolean on) { }
    public void setMaterial(GlassMaterial m2) { }
    public void setBlurAmount(float v) { frostAmount = v; invalidate(); }
    public void setBackdropSource(android.view.View v) { invalidate(); }
    public void invalidateGlass() { invalidate(); }
    public void setEnablePressEffect(boolean on) { pressEffect = on; }
    public void setPressScale(float s) { pressScale = s; }

    public void setGlassTint(int color, float alpha) {
        tintColor = color & 0xFFFFFF;
        tintAlpha = alpha;
        invalidate();
    }

    public void setAccessibilityMode(GlassAccessibilityMode mode) {
        opaque = (mode == GlassAccessibilityMode.FORCE_OPAQUE);
        invalidate();
    }

    // ---------------------------------------------------------------- 绘制
    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        boolean light = GlassKit.isLightTheme();
        float r = Math.min(cornerRadius, Math.min(w, h) / 2f);
        box.set(0, 0, w, h);

        Bitmap body = GlassKit.bodyBitmap();
        if (body == null) {
            fillPaint.setColor(light ? 0xFFF2F5F9 : 0xFF16202E);
            canvas.drawRoundRect(box, r, r, fillPaint);
            return;
        }

        getLocationOnScreen(loc);
        float kx = body.getWidth() / (float) Math.max(1, GlassKit.screenWidth());
        float ky = body.getHeight() / (float) Math.max(1, GlassKit.screenHeight());
        dstRect.set(0, 0, w, h);
        srcRect.set((int) (loc[0] * kx), (int) (loc[1] * ky),
                (int) ((loc[0] + w) * kx), (int) ((loc[1] + h) * ky));

        clipPath.reset();
        clipPath.addRoundRect(box, r, r, Path.Direction.CW);

        // 不做投影：用描边冒充阴影会在玻璃外面留下两圈同心轮廓线，看着像 bug。
        // 玻璃的边界只靠后面那一道边光交代。

        // ===================== 关掉液态玻璃：iOS7 那种厚磨砂 =====================
        if (opaque) {
            int save = canvas.save();
            canvas.clipPath(clipPath);
            bmpPaint.setAlpha(238);
            canvas.drawBitmap(body, srcRect, dstRect, bmpPaint);
            fillPaint.setColor(light ? 0x8CFFFFFF : 0x70FFFFFF);
            canvas.drawRect(dstRect, fillPaint);
            canvas.restoreToCount(save);
            linePaint.setColor(light ? 0x1A000000 : 0x22FFFFFF);
            linePaint.setStrokeWidth(Math.max(1f, getResources().getDisplayMetrics().density * 0.7f));
            canvas.drawRoundRect(box, r, r, linePaint);
            return;
        }

        // ===================== 液态玻璃：iOS26 那种通透玻璃 =====================
        float bevel = Math.max(6f, Math.min(bevelWidth * 0.95f, Math.min(w, h) * 0.24f));
        if (!pathsReady || pathW != w || pathH != h || pathR != r || pathBevel != bevel) {
            buildPaths(w, h, r, bevel);
        }
        float refrK = Math.max(0.35f, Math.min(1.6f, refractionHeight / Math.max(1f, bevel)));

        // 主体：一整块均匀的玻璃（不做环带折射 —— 离散分层的取景倍率不同，
        // 交界处会跳成一条条"跑道"式的横带，在 4.4 上没法做连续过渡）
        Bitmap clear = GlassKit.edgeBitmap();
        if (clear == null) clear = body;
        float ckx = clear.getWidth() / (float) Math.max(1, GlassKit.screenWidth());
        float cky = clear.getHeight() / (float) Math.max(1, GlassKit.screenHeight());
        srcRect.set((int) (loc[0] * ckx), (int) (loc[1] * cky),
                (int) ((loc[0] + w) * ckx), (int) ((loc[1] + h) * cky));
        clampSrc(srcRect, clear);
        int save = canvas.save();
        canvas.clipPath(clipPath);
        bmpPaint.setAlpha(BODY_ALPHA);
        canvas.drawBitmap(clear, srcRect, dstRect, bmpPaint);
        canvas.restoreToCount(save);

        // 自定义染色（默认 0）
        if (tintAlpha > 0.001f) {
            int s3 = canvas.save();
            canvas.clipPath(clipPath);
            fillPaint.setColor((tintColor & 0xFFFFFF) | (((int) (tintAlpha * 255)) << 24));
            canvas.drawRect(dstRect, fillPaint);
            canvas.restoreToCount(s3);
        }

        // 边光：左上最亮、中段几乎透明、右下再起一点
        if (rimShader == null || rimW != w || rimH != h) {
            rimShader = new LinearGradient(0, 0, w * 0.8f, h,
                    new int[]{0xE6FFFFFF, 0x1FFFFFFF, 0x8CFFFFFF},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP);
            rimW = w;
            rimH = h;
        }
        rimPaint.setShader(rimShader);
        rimPaint.setStrokeWidth(Math.max(1.6f, getResources().getDisplayMetrics().density * 1.4f));
        canvas.drawRoundRect(box, r, r, rimPaint);

        rimPaint.setShader(null);
    }

    private static void clampSrc(Rect src, Bitmap bmp) {
        if (src.left < 0) src.left = 0;
        if (src.top < 0) src.top = 0;
        if (src.right > bmp.getWidth()) src.right = bmp.getWidth();
        if (src.bottom > bmp.getHeight()) src.bottom = bmp.getHeight();
        if (src.right <= src.left) src.right = src.left + 1;
        if (src.bottom <= src.top) src.bottom = src.top + 1;
    }

    /** 边框切成 BANDS 条互不重叠的圆环带 + 一块中心区域（EVEN_ODD：外框减内框） */
    private void buildPaths(int w, int h, float r, float bevel) {
        for (int i = 0; i < BANDS; i++) {
            float out = bevel * i / BANDS;
            float in = bevel * (i + 1) / BANDS;
            Path p = bandPaths[i];
            p.reset();
            p.setFillType(Path.FillType.EVEN_ODD);
            bandRect.set(out, out, w - out, h - out);
            p.addRoundRect(bandRect, Math.max(0f, r - out), Math.max(0f, r - out),
                    Path.Direction.CW);
            bandRect.set(in, in, w - in, h - in);
            p.addRoundRect(bandRect, Math.max(0f, r - in), Math.max(0f, r - in),
                    Path.Direction.CW);
        }
        pathsReady = true;
        pathW = w;
        pathH = h;
        pathR = r;
        pathBevel = bevel;
    }

    // ---------------------------------------------------------------- 按压果冻
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (pressEffect) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    animate().scaleX(pressScale).scaleY(pressScale)
                            .setDuration(90).setInterpolator(new OvershootInterpolator(1.2f)).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    animate().scaleX(1f).scaleY(1f)
                            .setDuration(240).setInterpolator(new OvershootInterpolator(2.4f)).start();
                    break;
            }
        }
        return super.dispatchTouchEvent(e);
    }
}

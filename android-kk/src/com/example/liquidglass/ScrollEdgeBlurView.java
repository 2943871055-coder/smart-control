package com.example.liquidglass;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.View;
import android.widget.ScrollView;

/**
 * 悬浮栏背后的「渐进模糊条」。
 *
 * 原库用 RenderNode + RenderEffect 逐帧模糊下方内容（API 31+）。4.4 没有实时模糊，
 * 这里改成：把预模糊的壁纸底图按屏幕坐标贴进来，再用一条 alpha 渐变把它从边缘往中间
 * 抹掉 —— 视觉上就是内容滚到栏底下时被磨砂吃掉。
 *
 * 注意别用「深色渐变」充数：在深色壁纸上它读起来就是一块黑方块（踩过）。
 */
public class ScrollEdgeBlurView extends View {

    public enum Edge { TOP, BOTTOM }

    private final Paint frostPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect srcRect = new Rect();
    private final Rect dstRect = new Rect();
    private final int[] loc = new int[2];
    private Edge edge = Edge.TOP;
    private int maxRadius;
    private int lastH = -1;

    public ScrollEdgeBlurView(Context c) {
        super(c);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
        maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
    }

    public void setEdge(Edge e) {
        edge = e;
        lastH = -1;
        invalidate();
    }

    public void setMaxBlurRadius(int px) {
        maxRadius = px;
        invalidate();
    }

    /** 原库用来跟随某个 ScrollView 的滚动位置；这里贴的是整屏底图，不需要跟随。 */
    public void bindScrollView(ScrollView sv) { }

    @Override
    protected void onDraw(Canvas canvas) {
        // 原库这里是「逐帧模糊下方内容」。4.4 上只能用 saveLayer + DST_IN 蒙版模拟，
        // 每帧两次离屏合成，在骁龙 410 上是纯亏本买卖 —— 直接不画，
        // 顶栏的渐变遮罩（topScrim）和底栏玻璃已经够用了。
        if (true) return;
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        Bitmap frost = com.campus.plug.GlassKit.frost();
        if (frost == null) return;

        getLocationOnScreen(loc);
        float sx = frost.getWidth() / (float) Math.max(1, com.campus.plug.GlassKit.screenWidth());
        float sy = frost.getHeight() / (float) Math.max(1, com.campus.plug.GlassKit.screenHeight());
        srcRect.set((int) (loc[0] * sx), (int) (loc[1] * sy),
                (int) ((loc[0] + w) * sx), (int) ((loc[1] + h) * sy));
        dstRect.set(0, 0, w, h);

        int layer = canvas.saveLayer(0, 0, w, h, null, Canvas.ALL_SAVE_FLAG);
        canvas.drawBitmap(frost, srcRect, dstRect, frostPaint);
        if (lastH != h) {
            lastH = h;
            maskPaint.setShader(edge == Edge.TOP
                    ? new LinearGradient(0, 0, 0, h, 0xFF000000, 0x00000000,
                            Shader.TileMode.CLAMP)
                    : new LinearGradient(0, 0, 0, h, 0x00000000, 0xFF000000,
                            Shader.TileMode.CLAMP));
        }
        canvas.drawRect(0, 0, w, h, maskPaint);
        canvas.restoreToCount(layer);
    }
}

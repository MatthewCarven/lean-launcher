package net.iderror.leanlauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/**
 * One app on the grid, drawn by hand: no ImageView, no TextView, no layout pass.
 * With no bitmap it draws a placeholder: a tinted rounded square with the
 * label's first letter, so the grid is usable before any icon has loaded.
 */
final class AppCellView extends View {
    private static final int[] PLACEHOLDER_COLOURS = {
            0xFF3B6EA5, 0xFF2E8B57, 0xFF8E44AD, 0xFFC0392B,
            0xFFD35400, 0xFF16A085, 0xFF7F8C8D, 0xFF2C3E50,
    };

    private final int iconPx;
    private final float density;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint letterPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint labelPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint badgePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    AppEntry entry;
    private Bitmap icon;
    private int badge;
    private CharSequence shownLabel = "";
    private String letter = "";
    private int colour;

    AppCellView(Context c, int iconPx) {
        super(c);
        this.iconPx = iconPx;
        density = c.getResources().getDisplayMetrics().density;
        letterPaint.setColor(Color.WHITE);
        letterPaint.setTextAlign(Paint.Align.CENTER);
        letterPaint.setTextSize(iconPx * 0.45f);
        letterPaint.setFakeBoldText(true);
        labelPaint.setColor(Color.WHITE);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTextSize(12 * c.getResources().getDisplayMetrics().scaledDensity);
        labelPaint.setShadowLayer(3 * density, 0, density, 0xC0000000);
        badgePaint.setColor(Color.WHITE);
        badgePaint.setTextAlign(Paint.Align.CENTER);
        badgePaint.setTextSize(10 * density);
        badgePaint.setFakeBoldText(true);
    }

    void bind(AppEntry e, Bitmap icon, int badge) {
        if (entry == null || !entry.key.equals(e.key) || !entry.label.equals(e.label)) {
            entry = e;
            letter = e.label.isEmpty() ? "?" : e.label.substring(0, e.label.offsetByCodePoints(0, 1)).toUpperCase();
            colour = PLACEHOLDER_COLOURS[(e.pkg.hashCode() & 0x7FFFFFFF) % PLACEHOLDER_COLOURS.length];
            shownLabel = "";
            setContentDescription(e.label);
        }
        this.icon = icon;
        this.badge = badge;
        invalidate();
    }

    void setIcon(Bitmap b) {
        icon = b;
        invalidate();
    }

    void setBadge(int n) {
        if (n != badge) {
            badge = n;
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        int h = Math.round(8 * density + iconPx + 6 * density + (fm.descent - fm.ascent) + 8 * density);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        shownLabel = "";
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (entry == null) return;
        float left = (getWidth() - iconPx) / 2f;
        float top = 8 * density;
        if (icon != null) {
            canvas.drawBitmap(icon, null, rectOf(left, top, iconPx), bitmapPaint);
        } else {
            fill.setColor(colour);
            fill.setAlpha(200);
            float r = iconPx * 0.22f;
            canvas.drawRoundRect(rectOf(left, top, iconPx), r, r, fill);
            Paint.FontMetrics lm = letterPaint.getFontMetrics();
            canvas.drawText(letter, left + iconPx / 2f, top + iconPx / 2f - (lm.ascent + lm.descent) / 2f, letterPaint);
        }
        if (badge > 0) drawBadge(canvas, left + iconPx, top);

        if (shownLabel.length() == 0) {
            shownLabel = TextUtils.ellipsize(entry.label, labelPaint, getWidth() - 6 * density, TextUtils.TruncateAt.END);
        }
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float baseline = top + iconPx + 6 * density - fm.ascent;
        canvas.drawText(shownLabel, 0, shownLabel.length(), getWidth() / 2f, baseline, labelPaint);
    }

    private void drawBadge(Canvas canvas, float iconRight, float iconTop) {
        String text = badge > 99 ? "99+" : Integer.toString(badge);
        float h = 18 * density;
        float w = Math.max(h, badgePaint.measureText(text) + 10 * density);
        float cx = iconRight - 2 * density;
        float cy = iconTop + 2 * density;
        rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
        fill.setColor(0xFFE53935);
        fill.setAlpha(255);
        canvas.drawRoundRect(rect, h / 2f, h / 2f, fill);
        Paint.FontMetrics bm = badgePaint.getFontMetrics();
        canvas.drawText(text, cx, cy - (bm.ascent + bm.descent) / 2f, badgePaint);
    }

    private RectF rectOf(float left, float top, int size) {
        rect.set(left, top, left + size, top + size);
        return rect;
    }
}

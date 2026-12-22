package top.niunaijun.blackbox.utils;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

/**
 * A copy's app icon with its number in a circle of its accent color (clone switching, phase 1).
 * One drawing for every place a copy is shown: Hamzad's cards and lists, the launcher shortcuts
 * and the copy's own task in recents.
 */
public final class CloneBadge {
    /** Hamzad's gold: the color of a copy that has none stored yet. */
    public static final int DEFAULT_COLOR = 0xFFD9B566;
    /** Dark text on the (light) accent colors. */
    public static final int ON_COLOR = 0xFF1A1712;
    private static final String PERSIAN = "۰۱۲۳۴۵۶۷۸۹";

    private CloneBadge() {
    }

    /** Latin digits of [number] as Persian digits («۲»). */
    public static String persian(int number) {
        String s = Integer.toString(number);
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c >= '0' && c <= '9' ? PERSIAN.charAt(c - '0') : c);
        }
        return sb.toString();
    }

    /**
     * [icon] drawn at [size] px with a badge in the bottom-right corner: [color] circle, dark
     * ring, the copy's [number] in Persian digits. Returns null when [icon] is null.
     */
    public static Bitmap draw(Drawable icon, int number, int color, int size) {
        if (icon == null || size <= 0) return null;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        // Inset the icon a little so the badge does not cover too much of it.
        int inset = Math.round(size * 0.04f);
        icon.setBounds(inset, inset, size - inset, size - inset);
        icon.draw(canvas);
        float r = size * 0.22f;
        float ringW = Math.max(2f, size * 0.03f);
        float cx = size - r - ringW / 2f;
        float cy = size - r - ringW / 2f;
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(color | 0xFF000000);
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setColor(ON_COLOR);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(ringW);
        canvas.drawCircle(cx, cy, r, fill);
        canvas.drawCircle(cx, cy, r, ring);
        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(ON_COLOR);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setTextSize(number >= 10 ? r * 1.0f : r * 1.3f);
        float y = cy - (text.descent() + text.ascent()) / 2f;
        canvas.drawText(persian(number), cx, y, text);
        return bmp;
    }
}

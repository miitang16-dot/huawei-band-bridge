package io.github.bandbridge;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Charts for the health page. Plain {@link View} + {@link Canvas}, no libraries — the project rule.
 *
 * <p>Colours and shapes are copied from the Nexus health page (3.307: hero banner, six tiles,
 * record panes) so both apps look the same: hero tints 22% / 18%, tile tint 14% from the top-left,
 * card radii 20 / 16 / 18 dp, metric colours #EF8FA3 (heart rate), #7FB6E0 (SpO2), #F0B860 (steps),
 * #9C8FD6 (sleep), stress levels #8FC9A8 / #9CC3E6 / #F0C46A / #E98A7A and emotion
 * #F2A3B8 / #A9C8EA / #B3A4CC.</p>
 *
 * <p>Everything here is verified by compiling only; rendering was not checked on a device.</p>
 */
final class Charts {

    private Charts() { }

    /* ── palette (same values MainActivity uses, plus the per-metric accents) ── */

    static final class Palette {
        final boolean dark;
        final int bg, card, ink, sub, stroke, accent;
        static final int HR = 0xFFEF8FA3, SPO = 0xFF7FB6E0, STEP = 0xFFF0B860, SLEEP = 0xFF9C8FD6;
        static final int L1 = 0xFF8FC9A8, L2 = 0xFF9CC3E6, L3 = 0xFFF0C46A, L4 = 0xFFE98A7A;
        static final int E3 = 0xFFF2A3B8, E2 = 0xFFA9C8EA, E1 = 0xFFB3A4CC;

        Palette(boolean dark) {
            this.dark = dark;
            bg = dark ? 0xFF16131F : 0xFFFBF2F5;
            card = dark ? 0xFF221D21 : 0xFFFFFFFF;
            ink = dark ? 0xFFF1ECEE : 0xFF2B2326;
            sub = dark ? 0xFFA79CA1 : 0xFF7A6E73;
            stroke = dark ? Color.argb(28, 120, 80, 95) : Color.argb(34, 90, 62, 70);
            accent = 0xFFE58FA6;
        }

        static int stress(int level) { return level <= 1 ? L1 : level == 2 ? L2 : level == 3 ? L3 : level == 4 ? L4 : L1; }

        static int emotion(int code) { return code == 3 ? E3 : code == 2 ? E2 : code == 1 ? E1 : 0; }

        /** 0 = none, 1 relaxed, 2 normal, 3 medium, 4 high. */
        static int stressLevel(int v) { return v <= 0 ? 0 : v < 30 ? 1 : v < 60 ? 2 : v < 80 ? 3 : 4; }

        static String stressText(int v) { return v < 30 ? "放松" : v < 60 ? "正常" : v < 80 ? "中等" : "偏高"; }
    }

    static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    private static int alpha(int color, float a) {
        return Color.argb(Math.max(0, Math.min(255, (int) (a * 255))), Color.red(color), Color.green(color), Color.blue(color));
    }

    /* ── card background: rounded fill + border, optional Nexus tint ── */

    static final class PanelBg extends android.graphics.drawable.Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Path clip = new Path();
        private final float radius;
        private int color;
        private int tintColor;
        private float tintAlpha;
        private int heroPink, heroPurple;
        private boolean hero;

        PanelBg(int color, int strokeColor, float strokeDp, float radiusDp, float density) {
            this.color = color;
            this.radius = radiusDp * density;
            fill.setColor(color);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(strokeDp * density);
            stroke.setColor(strokeColor);
        }

        /** Nexus tile::before — linear gradient from the top-left, 14% opacity. */
        void setTileTint(int color, float a) {
            hero = false;
            tintColor = color;
            tintAlpha = a;
            tint.setShader(new LinearGradient(0, 0, 1, 1, alpha(color, a), Color.TRANSPARENT, Shader.TileMode.CLAMP));
            invalidateSelf();
        }

        /** Nexus hero banner — pink radial top-right 22%, purple radial bottom-left 18%. */
        void setHeroTints(int pink, int purple) {
            hero = true;
            heroPink = pink;
            heroPurple = purple;
            invalidateSelf();
        }

        @Override public void draw(Canvas c) {
            r.set(getBounds());
            clip.reset();
            clip.addRoundRect(r, radius, radius, Path.Direction.CW);
            fill.setColor(color);
            c.drawPath(clip, fill);
            if (hero) {
                int save = c.save();
                c.clipPath(clip);
                Paint p = tint;
                float w = r.width(), h = r.height();
                p.setShader(new RadialGradient(r.right, r.top, Math.max(w, h) * 0.95f,
                        alpha(heroPink, 0.22f), Color.TRANSPARENT, Shader.TileMode.CLAMP));
                c.drawRect(r, p);
                p.setShader(new RadialGradient(r.left, r.bottom, Math.max(w, h) * 0.85f,
                        alpha(heroPurple, 0.18f), Color.TRANSPARENT, Shader.TileMode.CLAMP));
                c.drawRect(r, p);
                c.restoreToCount(save);
            } else if (tintColor != 0) {
                int save = c.save();
                c.clipPath(clip);
                tint.setShader(new LinearGradient(r.left, r.top, r.left + r.width() * 0.7f, r.top + r.height() * 1.35f,
                        alpha(tintColor, tintAlpha), Color.TRANSPARENT, Shader.TileMode.CLAMP));
                c.drawRect(r, tint);
                c.restoreToCount(save);
            }
            c.drawPath(clip, stroke);
        }

        @Override public void setAlpha(int a) { fill.setAlpha(a); invalidateSelf(); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { fill.setColorFilter(cf); }
    }

    /* ── tiny views: coloured dot / emotion orb / progress bar ── */

    static final class DotView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int color = 0xFFC9C3C6;
        private boolean glow;

        DotView(Context c) { super(c); }

        void setColor(int color, boolean glow) { this.color = color; this.glow = glow; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, rad = Math.min(cx, cy);
            if (glow) {
                p.setColor(alpha(color, 0.25f));
                c.drawCircle(cx, cy, rad * 2f, p);
            }
            p.setColor(color);
            c.drawCircle(cx, cy, rad, p);
        }
    }

    /** Emotion orb: Nexus .bm-orb / .hv-orb — a coloured ball with a highlight at 35% 30%. */
    static final class OrbView extends View {
        private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hi = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int color;
        private boolean none = true;

        OrbView(Context c) { super(c); }

        void setColor(int color) { this.color = color; this.none = color == 0; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, rad = Math.min(cx, cy);
            if (none) {
                base.setShader(new RadialGradient(cx, cy, rad, alpha(0xFF9A8E93, 0.30f), alpha(0xFF9A8E93, 0.10f), Shader.TileMode.CLAMP));
            } else {
                base.setShader(new RadialGradient(cx, cy, rad, color, alpha(color, 0f), Shader.TileMode.CLAMP));
                hi.setColor(alpha(0xFFFFFFFF, 0.55f));
                c.drawCircle(cx - rad * 0.15f, cy - rad * 0.25f, rad * 0.42f, hi);
            }
            c.drawCircle(cx, cy, rad, base);
        }
    }

    /** Thin progress track (Nexus .hv-bar): 6dp, rounded, filled from the left. */
    static final class MiniBarView extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float fraction;
        private int color, trackColor;

        MiniBarView(Context c) { super(c); }

        void setFraction(float f) { this.fraction = Math.max(0, Math.min(1, f)); invalidate(); }

        void setColors(int color, int trackColor) { this.color = color; this.trackColor = trackColor; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), rad = h / 2f;
            track.setColor(trackColor);
            c.drawRoundRect(new RectF(0, 0, getWidth(), h), rad, rad, track);
            if (fraction <= 0) return;
            fill.setColor(color);
            c.drawRoundRect(new RectF(0, 0, getWidth() * fraction, h), rad, rad, fill);
        }
    }

    /* ── heart-rate tile sparkline (Nexus .hv-spark: today in 15-minute bins) ── */

    static final class SparkView extends View {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int[] vals = new int[0];
        private int color;

        SparkView(Context c) { super(c); line.setStyle(Paint.Style.STROKE); line.setStrokeCap(Paint.Cap.ROUND); line.setStrokeJoin(Paint.Join.ROUND); }

        void setData(int[] vals, int color) { this.vals = vals == null ? new int[0] : vals; this.color = color; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            if (vals.length < 2) return;
            float w = getWidth(), h = getHeight();
            line.setColor(color);
            line.setStrokeWidth(dp(getContext(), 1.6f));
            int mn = Integer.MAX_VALUE, mx = Integer.MIN_VALUE;
            for (int v : vals) { if (v > 0) { mn = Math.min(mn, v); mx = Math.max(mx, v); } }
            if (mn == Integer.MAX_VALUE) return;
            if (mx - mn < 10) { mn -= 5; mx += 5; }
            Path p = new Path();
            boolean started = false;
            for (int i = 0; i < vals.length; i++) {
                if (vals[i] <= 0) { started = false; continue; }
                float x = i / (float) (vals.length - 1) * w;
                float y = h - 1 - (vals[i] - mn) / (float) (mx - mn) * (h - 2);
                if (started) p.lineTo(x, y); else { p.moveTo(x, y); started = true; }
            }
            c.drawPath(p, line);
        }
    }

    /* ── today's heart rate, 24 h line (Nexus BandHistory .bh-chart) ── */

    static final class HrLineView extends View {
        private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long dayStart;
        private long now;
        private long[] t = new long[0];
        private int[] v = new int[0];
        private int color, gridColor, cardColor;

        HrLineView(Context c) {
            super(c);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeJoin(Paint.Join.ROUND);
            line.setStrokeCap(Paint.Cap.ROUND);
        }

        void setData(long dayStart, long now, long[] t, int[] v, int color, int gridColor, int cardColor) {
            this.dayStart = dayStart; this.now = Math.max(now, dayStart + 60_000L);
            this.t = t; this.v = v;
            this.color = color; this.gridColor = gridColor; this.cardColor = cardColor;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            bgPaint.setColor(alpha(color, 0.05f));
            c.drawRoundRect(new RectF(0, 0, w, h), dp(getContext(), 8), dp(getContext(), 8), bgPaint);

            grid.setColor(gridColor);
            grid.setStrokeWidth(1);
            for (int hour : new int[]{6, 12, 18}) {
                float x = hour / 24f * w;
                c.drawLine(x, 0, x, h, grid);
            }
            if (t.length == 0) return;
            line.setColor(color);
            line.setStrokeWidth(dp(getContext(), 1.6f));
            // same mapping as Nexus: value 40–180 across the height, 11-minute gaps break the line
            long span = Math.max(1L, 24L * 3600_000L);
            Path p = new Path();
            long prev = 0;
            float lastX = 0, lastY = 0;
            boolean any = false;
            for (int i = 0; i < t.length; i++) {
                if (v[i] <= 0) continue;
                long tt = t[i];
                if (tt < dayStart || tt > dayStart + span) continue;
                float frac = (tt - dayStart) / (float) span;
                float x = frac * w;
                float y = h - 2 - clamp((v[i] - 40f) / 140f) * (h - 4);
                if (prev > 0 && tt - prev <= 11 * 60_000L) p.lineTo(x, y);
                else p.moveTo(x, y);
                prev = tt; lastX = x; lastY = y; any = true;
            }
            if (!any) return;
            c.drawPath(p, line);
            // the "current" point: newest sample, ringed so it reads on top of the line
            dot.setColor(cardColor);
            c.drawCircle(lastX, lastY, dp(getContext(), 4.6f), dot);
            dot.setColor(color);
            c.drawCircle(lastX, lastY, dp(getContext(), 3.1f), dot);
        }

        private static float clamp(float f) { return f < 0 ? 0 : f > 1 ? 1 : f; }
    }

    /* ── sleep stages for one night (Nexus BandHistory .bh-hyp) ── */

    static final class SleepStageView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private long[] start = new long[0];
        private int[] min = new int[0];
        private int[] code = new int[0];
        private long fall, wake;
        private int sleepColor, trackColor;
        private boolean dark;

        SleepStageView(Context c) { super(c); }

        void setData(long fall, long wake, long[] start, int[] min, int[] code, int sleepColor, int trackColor, boolean dark) {
            this.fall = fall; this.wake = wake; this.start = start; this.min = min; this.code = code;
            this.sleepColor = sleepColor; this.trackColor = trackColor; this.dark = dark;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), rad = Math.min(dp(getContext(), 6), h / 2f);
            track.setColor(trackColor);
            r.set(0, 0, getWidth(), h);
            c.drawRoundRect(r, rad, rad, track);
            if (wake <= fall || start.length == 0) return;
            float span = wake - fall;
            float gap = dp(getContext(), 0.7f);
            for (int i = 0; i < start.length; i++) {
                if (min[i] <= 0) continue;
                float x0 = Math.max(0, (start[i] - fall) / span * getWidth());
                float x1 = Math.min(getWidth(), (start[i] + min[i] * 60_000L - fall) / span * getWidth());
                if (x1 - x0 < 1) x1 = x0 + 1;
                p.setColor(stageColor(code[i]));
                r.set(x0 + (i == 0 ? 0 : gap), 0, x1, h);
                float rr = Math.min(rad, (x1 - x0) / 2f);
                c.drawRoundRect(r, rr, rr, p);
            }
        }

        private int stageColor(int code) {
            switch (code) {
                case 3: return mix(sleepColor, 0xFF3A2A6A, 0.05f);              // deep: sleep colour into dark violet
                case 1: return alpha(sleepColor, dark ? 0.55f : 0.62f);         // light
                case 2: return 0xFF8FB7E8;                                      // REM
                case 4: return 0xFFF0C46A;                                      // awake
                default: return alpha(sleepColor, 0.30f);
            }
        }
    }

    private static int mix(int a, int b, float f) {
        return Color.rgb((int) (Color.red(a) * (1 - f) + Color.red(b) * f),
                (int) (Color.green(a) * (1 - f) + Color.green(b) * f),
                (int) (Color.blue(a) * (1 - f) + Color.blue(b) * f));
    }

    /* ── stress over a day (Nexus BandMood .bm-plot: four level bands, dots, dashed line) ── */

    static final class StressTimelineView extends View {
        private final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long dayStart;
        private long[] t = new long[0];
        private int[] v = new int[0];
        private int cardColor;

        StressTimelineView(Context c) {
            super(c);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(dp(c, 1.2f));
            line.setPathEffect(new android.graphics.DashPathEffect(new float[]{dp(c, 3), dp(c, 4)}, 0));
        }

        void setData(long dayStart, long[] t, int[] v, int cardColor) {
            this.dayStart = dayStart; this.t = t; this.v = v; this.cardColor = cardColor;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            band.setColor(alpha(Palette.L4, 0.16f)); c.drawRect(0, 0, w, h * 0.20f, band);
            band.setColor(alpha(Palette.L3, 0.16f)); c.drawRect(0, h * 0.20f, w, h * 0.40f, band);
            band.setColor(alpha(Palette.L2, 0.16f)); c.drawRect(0, h * 0.40f, w, h * 0.70f, band);
            band.setColor(alpha(Palette.L1, 0.16f)); c.drawRect(0, h * 0.70f, w, h, band);
            if (t.length == 0) return;
            line.setColor(Color.argb(0x4D, 0x80, 0x80, 0x80));
            Path p = new Path();
            for (int i = 0; i < t.length; i++) {
                float x = xOf(t[i], w), y = yOf(v[i], h);
                if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
            }
            if (t.length > 1) c.drawPath(p, line);
            for (int i = 0; i < t.length; i++) {
                float x = xOf(t[i], w), y = yOf(v[i], h);
                ring.setColor(cardColor);
                c.drawCircle(x, y, dp(getContext(), 4.7f), ring);
                dot.setColor(Palette.stress(Palette.stressLevel(v[i])));
                c.drawCircle(x, y, dp(getContext(), 3.6f), dot);
            }
        }

        private float xOf(long tms, float w) {
            float f = (tms - dayStart) / 86_400_000f;
            f = f < 0 ? 0 : f > 1 ? 1 : f;
            return dp(getContext(), 4) + f * (w - dp(getContext(), 8));
        }

        private float yOf(int v, float h) {
            float f = Math.max(0, Math.min(100, v)) / 100f;
            return h - f * h;
        }
    }

    /* ── emotion blocks over a day (Nexus BandMood .bm-strip) ── */

    static final class EmotionStripView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private long dayStart;
        private long[] start = new long[0];
        private long[] end = new long[0];
        private int[] code = new int[0];
        private int trackColor;

        EmotionStripView(Context c) { super(c); }

        void setData(long dayStart, long[] start, long[] end, int[] code, int trackColor) {
            this.dayStart = dayStart; this.start = start; this.end = end; this.code = code; this.trackColor = trackColor;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), rad = dp(getContext(), 8);
            track.setColor(trackColor);
            r.set(0, 0, w, h);
            c.drawRoundRect(r, rad, rad, track);
            for (int i = 0; i < start.length; i++) {
                float x0 = Math.max(0, (start[i] - dayStart) / 86_400_000f * w);
                long e = end[i] > start[i] ? end[i] : start[i] + 60_000L;
                float x1 = Math.min(w, (e - dayStart) / 86_400_000f * w);
                if (x1 - x0 < dp(getContext(), 2)) x1 = x0 + dp(getContext(), 2);
                p.setColor(Palette.emotion(code[i]));
                float rr = Math.min(dp(getContext(), 3), (x1 - x0) / 2);
                r.set(x0, 0, x1, h);
                c.drawRoundRect(r, rr, rr, p);
            }
        }
    }

    /* ── steps per hour (Nexus BandHistory .bh-bars) ── */

    static final class HourBarsView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int[] hours = new int[24];
        private int color;

        HourBarsView(Context c) { super(c); }

        void setData(int[] hours, int color) { this.hours = hours == null ? new int[24] : hours; this.color = color; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            int max = 0;
            for (int v : hours) max = Math.max(max, v);
            if (max <= 0) return;
            float slot = w / 24f;
            float barW = slot * 0.70f;
            float gap = (slot - barW) / 2f;
            p.setColor(color);
            float rad = dp(getContext(), 1.5f);
            for (int i = 0; i < 24; i++) {
                if (hours[i] <= 0) continue;
                float bh = Math.max(dp(getContext(), 1), hours[i] / (float) max * (h - 2));
                float x = i * slot + gap;
                c.drawRoundRect(new RectF(x, h - bh, x + barW, h), rad, rad, p);
            }
        }
    }

    /* ══ ★0.1.22 T1/T2 可滑动时间轴（血氧点 / 心率折线）—— 跟 Nexus HrTimeline.vue 一套行为 ══
       · 1 小时 / 3 小时 / 全天 三档（setWindow），横向拖动对齐整点（松手吸附）
       · 按住 / 点一下：竖线 + 浮标（时间 + 数值），松手 2 秒后消失
       · 心率折线相隔 > 11 分钟没点就断开；静息心率画一条淡虚线
       · 血氧是手环定时测的点，全天最低点画一个小圈
       · 当前窗口变了通过 Listener.onWindow() 通知页面更新「这一小时 · 最高 …」那行字 */
    static final class TimelineView extends View {
        interface Listener { void onWindow(TimelineView v, long fromMs, long toMs, int winMin); }

        private final boolean lineMode;
        private final int color, gridColor, cardColor, subColor, inkColor;
        private final int yMin, yMax;
        private final Paint bgP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint crossP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tipBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tipStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelP = new Paint(Paint.ANTI_ALIAS_FLAG);

        private long dayStart, dayEnd, nowMs;
        private long[] t = new long[0];
        private int[] v = new int[0];
        private int resting;
        private int winMin = 60;
        private float startMin = 0f;
        private boolean hasDay = false;
        private int crossIdx = -1;
        private float crossX, crossY;
        private int crossV;
        private long crossT;
        private Listener listener;

        private final Handler h = new Handler(Looper.getMainLooper());
        private final int slop;
        private int ptrMode = 0;   // 0 none / 1 pending / 2 scroll / 3 read
        private float downX, downY, startScrollMin;
        private final Runnable hideR = () -> { if (crossIdx >= 0) { crossIdx = -1; invalidate(); } };
        private final Runnable longPressR = () -> {
            if (ptrMode == 1) {
                ptrMode = 3;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                showAt(downX);
            }
        };

        TimelineView(Context c, boolean lineMode, int color, int gridColor, int cardColor, int subColor, int inkColor) {
            super(c);
            this.lineMode = lineMode;
            this.color = color; this.gridColor = gridColor; this.cardColor = cardColor;
            this.subColor = subColor; this.inkColor = inkColor;
            this.yMin = lineMode ? 40 : 85;
            this.yMax = lineMode ? 180 : 100;
            lineP.setStyle(Paint.Style.STROKE);
            lineP.setStrokeJoin(Paint.Join.ROUND);
            lineP.setStrokeCap(Paint.Cap.ROUND);
            ringP.setStyle(Paint.Style.STROKE);
            crossP.setPathEffect(new DashPathEffect(new float[]{dp(c, 2), dp(c, 2)}, 0));
            tipStroke.setStyle(Paint.Style.STROKE);
            tipStroke.setStrokeWidth(Math.max(1f, dp(c, 1)));
            tipStroke.setColor(gridColor);
            textP.setColor(inkColor);
            textP.setFakeBoldText(true);
            labelP.setColor(subColor);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        void setListener(Listener l) { listener = l; }

        void setData(long dayStart, long dayEnd, long nowMs, long[] t, int[] v, int resting) {
            boolean newDay = !hasDay || dayStart != this.dayStart;
            this.dayStart = dayStart; this.dayEnd = dayEnd; this.nowMs = nowMs;
            this.t = t == null ? new long[0] : t;
            this.v = v == null ? new int[0] : v;
            this.resting = resting;
            if (newDay) {
                hasDay = true;
                startMin = defaultStart(winMin);
                crossIdx = -1;
            }
            clampStart();
            invalidate();
            notifyWindow();
        }

        int windowMinutes() { return winMin; }

        void setWindow(int w) {
            if (w == winMin) return;
            boolean fromAll = winMin >= 1440;
            float keep = Math.round(startMin / 60f) * 60f;
            winMin = w;
            crossIdx = -1;
            if (w >= 1440) startMin = 0f;
            else if (fromAll) startMin = defaultStart(w);
            else startMin = Math.min(keep, 1440 - w);
            clampStart();
            invalidate();
            notifyWindow();
        }

        private float defaultStart(int w) {
            if (w >= 1440) return 0f;
            if (nowMs >= dayStart && nowMs < dayEnd) {
                float nowMin = (nowMs - dayStart) / 60000f;
                int curH = (int) (nowMin / 60f);
                int wh = w / 60;
                int hh = wh <= 1 ? curH : curH - (wh - 1);
                return clampMin(Math.max(0, Math.min(24 - wh, hh)) * 60f);
            }
            return 0f;
        }

        private float clampMin(float m) { return Math.max(0f, Math.min(1440 - winMin, m)); }
        private void clampStart() { startMin = clampMin(startMin); }
        private long winFromMs() { return dayStart + (long) (startMin * 60000f); }
        private void notifyWindow() {
            if (listener != null) listener.onWindow(this, winFromMs(), winFromMs() + winMin * 60000L, winMin);
        }

        private float yOf(int val, float top, float bot) {
            float f = (val - yMin) / (float) (yMax - yMin);
            f = f < 0 ? 0 : f > 1 ? 1 : f;
            return top + (1 - f) * (bot - top);
        }

        private static String hhmm(long ms) { return new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(ms)); }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            bgP.setColor(alpha(color, 0.06f));
            c.drawRoundRect(new RectF(0, 0, w, h), dp(getContext(), 8), dp(getContext(), 8), bgP);

            float top = dp(getContext(), 6);
            float labelH = dp(getContext(), 16);
            float bot = h - labelH;
            long fromMs = winFromMs();
            long spanMs = winMin * 60000L;
            if (dayStart <= 0) return;

            gridP.setColor(gridColor);
            gridP.setStrokeWidth(1f);
            labelP.setTextSize(dp(getContext(), 9));
            int hourStep = winMin >= 1440 ? 3 : 1;
            float startH = startMin / 60f;
            int firstH = (int) Math.ceil(startH / hourStep) * hourStep;
            for (int hh = firstH; hh <= (startMin + winMin) / 60f + 0.001; hh += hourStep) {
                float x = (hh * 60f - startMin) / winMin * w;
                if (x < -1 || x > w + 1) continue;
                c.drawLine(x, 0, x, bot, gridP);
                String lab = hh + ":00";
                if (x < dp(getContext(), 14)) { labelP.setTextAlign(Paint.Align.LEFT); c.drawText(lab, x + dp(getContext(), 2), h - dp(getContext(), 3), labelP); }
                else if (x > w - dp(getContext(), 14)) { labelP.setTextAlign(Paint.Align.RIGHT); c.drawText(lab, Math.min(w - dp(getContext(), 2), x - dp(getContext(), 2)), h - dp(getContext(), 3), labelP); }
                else { labelP.setTextAlign(Paint.Align.CENTER); c.drawText(lab, x, h - dp(getContext(), 3), labelP); }
            }

            if (lineMode && resting > 0) {
                float ry = yOf(resting, top, bot);
                crossP.setColor(alpha(subColor, 0.55f));
                crossP.setStrokeWidth(Math.max(1f, dp(getContext(), 0.9f)));
                c.drawLine(0, ry, w, ry, crossP);
                labelP.setTextAlign(Paint.Align.RIGHT);
                labelP.setColor(alpha(subColor, 0.85f));
                float ly = ry > top + dp(getContext(), 10) ? ry - dp(getContext(), 4) : ry + dp(getContext(), 10);
                c.drawText("静息 " + resting, w - dp(getContext(), 5), ly, labelP);
                labelP.setColor(subColor);
            }

            if (lineMode) {
                lineP.setColor(color);
                lineP.setStrokeWidth(dp(getContext(), 1.8f));
                Path p = new Path();
                long prev = 0;
                boolean any = false;
                for (int i = 0; i < Math.min(t.length, v.length); i++) {
                    if (v[i] <= 0) continue;
                    long tm = t[i];
                    if (tm < fromMs || tm >= fromMs + spanMs) continue;
                    float x = (tm - fromMs) / (float) spanMs * w;
                    float y = yOf(v[i], top, bot);
                    if (prev > 0 && tm - prev <= 11 * 60_000L) p.lineTo(x, y); else { p.moveTo(x, y); any = true; }
                    prev = tm; any = true;
                }
                if (any) c.drawPath(p, lineP);
            } else {
                dotP.setColor(color);
                int minIdx = -1;
                for (int i = 0; i < Math.min(t.length, v.length); i++) {
                    if (v[i] <= 0) continue;
                    if (minIdx < 0 || v[i] < v[minIdx]) minIdx = i;
                    long tm = t[i];
                    if (tm < fromMs || tm >= fromMs + spanMs) continue;
                    float x = (tm - fromMs) / (float) spanMs * w;
                    float y = yOf(v[i], top, bot);
                    c.drawCircle(x, y, dp(getContext(), 2.1f), dotP);
                }
                if (minIdx >= 0 && t[minIdx] >= fromMs && t[minIdx] < fromMs + spanMs) {
                    float x = (t[minIdx] - fromMs) / (float) spanMs * w;
                    float y = yOf(v[minIdx], top, bot);
                    ringP.setColor(color);
                    ringP.setStrokeWidth(dp(getContext(), 1.6f));
                    c.drawCircle(x, y, dp(getContext(), 5.4f), ringP);
                }
            }

            if (crossIdx >= 0 && crossT >= fromMs && crossT < fromMs + spanMs) {
                float x = (crossT - fromMs) / (float) spanMs * w;
                float y = yOf(crossV, top, bot);
                crossP.setColor(alpha(inkColor, 0.55f));
                crossP.setStrokeWidth(Math.max(1f, dp(getContext(), 0.9f)));
                c.drawLine(x, 0, x, bot, crossP);
                dotP.setColor(cardColor);
                c.drawCircle(x, y, dp(getContext(), 4.8f), dotP);
                dotP.setColor(color);
                c.drawCircle(x, y, dp(getContext(), 3.2f), dotP);

                String tip = hhmm(crossT) + " · " + crossV + (lineMode ? " 次/分" : "%");
                textP.setTextSize(dp(getContext(), 11));
                float tw = textP.measureText(tip);
                tipBg.setColor(cardColor);
                float bw = tw + dp(getContext(), 14), bh = dp(getContext(), 22);
                float bx = Math.max(dp(getContext(), 3), Math.min(w - bw - dp(getContext(), 3), x - bw / 2f));
                float by = y > top + dp(getContext(), 36) ? y - dp(getContext(), 34) : Math.min(bot - bh, y + dp(getContext(), 10));
                RectF r = new RectF(bx, by, bx + bw, by + bh);
                c.drawRoundRect(r, dp(getContext(), 8), dp(getContext(), 8), tipBg);
                c.drawRoundRect(r, dp(getContext(), 8), dp(getContext(), 8), tipStroke);
                Paint.FontMetrics fm = textP.getFontMetrics();
                float ty = by + bh / 2f - (fm.ascent + fm.descent) / 2f;
                textP.setTextAlign(Paint.Align.LEFT);
                c.drawText(tip, bx + dp(getContext(), 7), ty, textP);
            }
        }

        private void moveScroll(float dx) {
            int w = getWidth();
            if (w <= 0) return;
            startMin = clampMin(startScrollMin - dx / w * winMin);
            crossIdx = -1;
            invalidate();
            notifyWindow();
        }

        private void snapNow() {
            if (winMin >= 1440) return;
            startMin = clampMin(Math.round(startMin / 60f) * 60f);
            invalidate();
            notifyWindow();
        }

        private void showAt(float x) {
            int w = getWidth();
            if (w <= 0 || t.length == 0) return;
            long fromMs = winFromMs(), toMs = fromMs + winMin * 60000L;
            long tm = fromMs + (long) (Math.max(0, Math.min(w, x)) / (float) w * winMin * 60000f);
            int best = -1;
            long bestD = Long.MAX_VALUE;
            for (int i = 0; i < Math.min(t.length, v.length); i++) {
                if (v[i] <= 0) continue;
                if (t[i] < fromMs || t[i] >= toMs) continue;
                long d = Math.abs(t[i] - tm);
                if (d < bestD) { bestD = d; best = i; }
            }
            if (best < 0) { crossIdx = -1; invalidate(); return; }
            crossIdx = best;
            crossT = t[best]; crossV = v[best];
            crossX = (crossT - fromMs) / (float) (winMin * 60000L) * w;
            crossY = yOf(crossV, dp(getContext(), 6), getHeight() - dp(getContext(), 16));
            invalidate();
        }

        private void scheduleHide() {
            h.removeCallbacks(hideR);
            h.postDelayed(hideR, 2000L);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    h.removeCallbacks(hideR);
                    h.removeCallbacks(longPressR);
                    downX = e.getX(); downY = e.getY();
                    startScrollMin = startMin;
                    ptrMode = 1;
                    h.postDelayed(longPressR, 200L);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getX() - downX, dy = e.getY() - downY;
                    if (ptrMode == 1) {
                        if (Math.abs(dx) > slop && Math.abs(dx) >= Math.abs(dy)) {
                            h.removeCallbacks(longPressR);
                            ptrMode = 2;
                            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                            startScrollMin = startMin;
                            moveScroll(dx);
                        }
                    } else if (ptrMode == 2) {
                        moveScroll(dx);
                    } else if (ptrMode == 3) {
                        showAt(e.getX());
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    h.removeCallbacks(longPressR);
                    if (ptrMode == 1) { showAt(e.getX()); scheduleHide(); }
                    else if (ptrMode == 3) scheduleHide();
                    else if (ptrMode == 2) snapNow();
                    ptrMode = 0;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    h.removeCallbacks(longPressR);
                    if (ptrMode == 2) snapNow();
                    ptrMode = 0;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
            }
            return super.onTouchEvent(e);
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            h.removeCallbacks(hideR);
            h.removeCallbacks(longPressR);
        }
    }

    /* ══ ★0.1.22 T3 睡眠详情时间轴（按真实时长画阶段色块，横向滑 + 按住看阶段 / 当时心率）══ */
    static final class SleepDetailView extends View {
        private final Paint bgP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rectP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tipBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tipStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textP = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final int sleepColor, trackColor, cardColor, subColor, inkColor, gridColor;
        private final boolean dark;
        private long fall, wake;
        private long[] runStart = new long[0];
        private int[] runMin = new int[0];
        private int[] runCode = new int[0];
        private long[] hrT = new long[0];
        private int[] hrV = new int[0];
        private float startMin = 0f;
        private boolean hasData = false;

        private int crossStage = -1;
        private int crossHr = -1;
        private long crossT;
        private float crossX;
        private boolean crossOn = false;

        private final Handler h = new Handler(Looper.getMainLooper());
        private final int slop;
        private int ptrMode = 0;
        private float downX, downY, startScrollMin;
        private final Runnable hideR = () -> { if (crossOn) { crossOn = false; invalidate(); } };
        private final Runnable longPressR = () -> {
            if (ptrMode == 1) {
                ptrMode = 3;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                showAt(downX);
            }
        };

        SleepDetailView(Context c, int sleepColor, int trackColor, int cardColor, int gridColor, int subColor, int inkColor, boolean dark) {
            super(c);
            this.sleepColor = sleepColor; this.trackColor = trackColor; this.cardColor = cardColor;
            this.gridColor = gridColor; this.subColor = subColor; this.inkColor = inkColor; this.dark = dark;
            lineP.setStyle(Paint.Style.STROKE);
            lineP.setPathEffect(new DashPathEffect(new float[]{dp(c, 2), dp(c, 2)}, 0));
            tipStroke.setStyle(Paint.Style.STROKE);
            tipStroke.setStrokeWidth(Math.max(1f, dp(c, 1)));
            tipStroke.setColor(gridColor);
            textP.setColor(inkColor);
            textP.setFakeBoldText(true);
            labelP.setColor(subColor);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        void setData(long fall, long wake, long[] runStart, int[] runMin, int[] runCode, long[] hrT, int[] hrV) {
            boolean newNight = !hasData || fall != this.fall || wake != this.wake;
            this.fall = fall; this.wake = wake;
            this.runStart = runStart == null ? new long[0] : runStart;
            this.runMin = runMin == null ? new int[0] : runMin;
            this.runCode = runCode == null ? new int[0] : runCode;
            this.hrT = hrT == null ? new long[0] : hrT;
            this.hrV = hrV == null ? new int[0] : hrV;
            if (newNight) { hasData = true; startMin = 0f; crossOn = false; }
            clamp();
            invalidate();
        }

        private float totalMin() { return wake > fall ? (wake - fall) / 60000f : 1f; }
        private float visibleMin() { return Math.min(270f, totalMin()); }   // 一屏约 4.5 小时
        private float maxStart() { return Math.max(0f, totalMin() - visibleMin()); }
        private float clamp(float m) { return Math.max(0f, Math.min(maxStart(), m)); }
        private void clamp() { startMin = clamp(startMin); }
        private float pxPerMin() {
            float vis = Math.max(1f, visibleMin());
            return Math.max(1f, getWidth()) / vis;
        }
        private int stageAt(long t) {
            for (int i = 0; i < runStart.length; i++) {
                if (runMin[i] <= 0) continue;
                long a = runStart[i], b = a + runMin[i] * 60_000L;
                if (t >= a && t < b) return runCode[i];
            }
            return 0;
        }
        private int hrAt(long t) {
            long bestD = Long.MAX_VALUE;
            int best = -1;
            for (int i = 0; i < Math.min(hrT.length, hrV.length); i++) {
                if (hrV[i] <= 0) continue;
                long d = Math.abs(hrT[i] - t);
                if (d < bestD) { bestD = d; best = i; }
            }
            return (best >= 0 && bestD <= 90_000L) ? hrV[best] : -1;
        }
        private static String stageName(int code) {
            switch (code) {
                case 1: return "浅睡";
                case 2: return "快速眼动";
                case 3: return "深睡";
                case 4: return "清醒";
                case 5: return "小睡";
                default: return "没有记录";
            }
        }
        private static String hhmm(long ms) { return new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(ms)); }

        private int stageColor(int code) {
            switch (code) {
                case 3: return mix(sleepColor, 0xFF3A2A6A, 0.05f);
                case 1: return alpha(sleepColor, dark ? 0.55f : 0.62f);
                case 2: return 0xFF8FB7E8;
                case 4: return 0xFFF0C46A;
                default: return alpha(sleepColor, 0.30f);
            }
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0 || wake <= fall) return;
            bgP.setColor(alpha(trackColor, 0.75f));
            c.drawRoundRect(new RectF(0, 0, w, h), dp(getContext(), 8), dp(getContext(), 8), bgP);
            float laneTop = dp(getContext(), 10), laneH = dp(getContext(), 28), laneBot = laneTop + laneH;
            float ppm = pxPerMin();
            float relStart = (fall / 60000f) + startMin;
            float relEnd = relStart + visibleMin();

            /* track */
            float rad = dp(getContext(), 6);
            Path clip = new Path();
            clip.addRoundRect(new RectF(0, laneTop, w, laneBot), rad, rad, Path.Direction.CW);
            int save = c.save();
            c.clipPath(clip);
            trackP.setColor(alpha(subColor, 0.14f));
            c.drawRect(0, laneTop, w, laneBot, trackP);
            rectP.setColor(0);
            for (int i = 0; i < runStart.length; i++) {
                if (runMin[i] <= 0) continue;
                float a = runStart[i] / 60000f, b = a + runMin[i];
                float x0 = (a - relStart) * ppm;
                float x1 = (b - relStart) * ppm;
                if (x1 < 0 || x0 > w) continue;
                x0 = Math.max(0, x0); x1 = Math.min(w, x1);
                if (x1 - x0 < 1f) x1 = x0 + 1f;
                rectP.setColor(stageColor(runCode[i]));
                c.drawRect(x0, laneTop, x1, laneBot, rectP);
            }
            c.restoreToCount(save);

            /* hour ticks + labels */
            gridP.setColor(gridColor);
            gridP.setStrokeWidth(1f);
            labelP.setTextSize(dp(getContext(), 9));
            long firstHour = (long) Math.ceil((fall / 3600000.0) + startMin * 60000.0 / 3600000.0) * 3600000L;
            for (long tm = firstHour; tm <= wake; tm += 3600000L) {
                float x = ((tm - fall) / 60000f - startMin) * ppm;
                if (x < -1 || x > w + 1) continue;
                c.drawLine(x, dp(getContext(), 5), x, laneBot + dp(getContext(), 4), gridP);
                String lab = hhmm(tm);
                if (x < dp(getContext(), 14)) { labelP.setTextAlign(Paint.Align.LEFT); c.drawText(lab, x + dp(getContext(), 2), h - dp(getContext(), 3), labelP); }
                else if (x > w - dp(getContext(), 14)) { labelP.setTextAlign(Paint.Align.RIGHT); c.drawText(lab, Math.min(w - dp(getContext(), 2), x - dp(getContext(), 2)), h - dp(getContext(), 3), labelP); }
                else { labelP.setTextAlign(Paint.Align.CENTER); c.drawText(lab, x, h - dp(getContext(), 3), labelP); }
            }

            if (crossOn) {
                long fromMs = fall + (long) (startMin * 60000f);
                if (crossT >= fromMs && crossT <= fromMs + visibleMin() * 60000f) {
                    float x = ((crossT - fall) / 60000f - startMin) * ppm;
                    lineP.setColor(alpha(inkColor, 0.55f));
                    lineP.setStrokeWidth(Math.max(1f, dp(getContext(), 0.9f)));
                    c.drawLine(x, 0, x, laneBot + dp(getContext(), 4), lineP);
                    dotP.setColor(cardColor);
                    c.drawCircle(x, laneTop + laneH / 2f, dp(getContext(), 5.2f), dotP);
                    dotP.setColor(inkColor);
                    c.drawCircle(x, laneTop + laneH / 2f, dp(getContext(), 3.4f), dotP);

                    String tip = hhmm(crossT) + " · " + stageName(crossStage) + (crossHr > 0 ? " · 心率 " + crossHr : "");
                    textP.setTextSize(dp(getContext(), 11));
                    float tw = textP.measureText(tip);
                    float bw = tw + dp(getContext(), 14), bh = dp(getContext(), 22);
                    float bx = Math.max(dp(getContext(), 3), Math.min(w - bw - dp(getContext(), 3), x - bw / 2f));
                    RectF r = new RectF(bx, 0, bx + bw, bh);
                    tipBg.setColor(cardColor);
                    c.drawRoundRect(r, dp(getContext(), 8), dp(getContext(), 8), tipBg);
                    c.drawRoundRect(r, dp(getContext(), 8), dp(getContext(), 8), tipStroke);
                    Paint.FontMetrics fm = textP.getFontMetrics();
                    float ty = bh / 2f - (fm.ascent + fm.descent) / 2f;
                    textP.setTextAlign(Paint.Align.LEFT);
                    c.drawText(tip, bx + dp(getContext(), 7), ty, textP);
                }
            }
        }

        private void moveScroll(float dx) {
            int w = getWidth();
            if (w <= 0) return;
            startMin = clamp(startScrollMin - dx / pxPerMin());
            crossOn = false;
            invalidate();
        }

        private void snapNow() {
            if (maxStart() <= 0f) return;
            long leftMs = fall + (long) (startMin * 60000f);
            long target = Math.round(leftMs / 3600000.0) * 3600000L;
            startMin = clamp((target - fall) / 60000f);
            invalidate();
        }

        private void showAt(float x) {
            int w = getWidth();
            if (w <= 0 || wake <= fall) return;
            float rel = startMin + Math.max(0f, Math.min(w, x)) / pxPerMin();
            long tm = fall + (long) (rel * 60000f);
            if (tm < fall) tm = fall;
            if (tm > wake) tm = wake;
            crossOn = true;
            crossT = tm;
            crossStage = stageAt(tm);
            crossHr = hrAt(tm);
            crossX = ((tm - fall) / 60000f - startMin) * pxPerMin();
            invalidate();
        }

        private void scheduleHide() {
            h.removeCallbacks(hideR);
            h.postDelayed(hideR, 2000L);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    h.removeCallbacks(hideR);
                    h.removeCallbacks(longPressR);
                    downX = e.getX(); downY = e.getY();
                    startScrollMin = startMin;
                    ptrMode = 1;
                    h.postDelayed(longPressR, 200L);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getX() - downX, dy = e.getY() - downY;
                    if (ptrMode == 1) {
                        if (Math.abs(dx) > slop && Math.abs(dx) >= Math.abs(dy)) {
                            h.removeCallbacks(longPressR);
                            ptrMode = 2;
                            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                            startScrollMin = startMin;
                            moveScroll(dx);
                        }
                    } else if (ptrMode == 2) {
                        moveScroll(dx);
                    } else if (ptrMode == 3) {
                        showAt(e.getX());
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    h.removeCallbacks(longPressR);
                    if (ptrMode == 1) { showAt(e.getX()); scheduleHide(); }
                    else if (ptrMode == 3) scheduleHide();
                    else if (ptrMode == 2) snapNow();
                    ptrMode = 0;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    h.removeCallbacks(longPressR);
                    if (ptrMode == 2) snapNow();
                    ptrMode = 0;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
            }
            return super.onTouchEvent(e);
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            h.removeCallbacks(hideR);
            h.removeCallbacks(longPressR);
        }
    }

    /* ══ ★0.1.22 T6 多天日均压力折线（最近 7 / 30 天；点某一天回调） ══════════════════ */
    static final class TrendLineView extends View {
        interface OnDay { void onDay(int index, long dayStartMs); }

        private final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint selP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int cardColor, subColor;
        private long[] days = new long[0];
        private int[] avg = new int[0];
        private int[] cnt = new int[0];
        private long selDay;
        private OnDay onDay;
        private final int slop;
        private float downX, downY;

        TrendLineView(Context c, int cardColor, int subColor) {
            super(c);
            this.cardColor = cardColor; this.subColor = subColor;
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(dp(c, 1.6f));
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
            labelP.setColor(subColor);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        void setOnDay(OnDay l) { onDay = l; }

        void setData(long[] days, int[] avg, int[] cnt, long selDay) {
            this.days = days == null ? new long[0] : days;
            this.avg = avg == null ? new int[0] : avg;
            this.cnt = cnt == null ? new int[0] : cnt;
            this.selDay = selDay;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            int n = Math.min(days.length, Math.min(avg.length, cnt.length));
            if (w <= 0 || h <= 0 || n <= 0) return;
            float labelH = dp(getContext(), 14);
            float top = 0, bot = h - labelH;
            float ph = bot - top;
            band.setColor(alpha(Palette.L4, 0.16f)); c.drawRect(0, top, w, top + ph * 0.20f, band);
            band.setColor(alpha(Palette.L3, 0.16f)); c.drawRect(0, top + ph * 0.20f, w, top + ph * 0.40f, band);
            band.setColor(alpha(Palette.L2, 0.16f)); c.drawRect(0, top + ph * 0.40f, w, top + ph * 0.70f, band);
            band.setColor(alpha(Palette.L1, 0.16f)); c.drawRect(0, top + ph * 0.70f, w, bot, band);

            float slot = w / (float) n;

            /* selected day highlight */
            if (selDay > 0) {
                for (int i = 0; i < n; i++) {
                    if (days[i] == selDay) {
                        selP.setColor(alpha(subColor, 0.10f));
                        c.drawRoundRect(new RectF(i * slot, top, (i + 1) * slot, bot), dp(getContext(), 5), dp(getContext(), 5), selP);
                        break;
                    }
                }
            }
            line.setColor(Color.argb(0x66, 0x80, 0x80, 0x80));
            float px = 0, py = 0;
            boolean prev = false;
            for (int i = 0; i < n; i++) {
                if (cnt[i] <= 0 || avg[i] <= 0) { prev = false; continue; }
                float x = (i + 0.5f) / n * w;
                float y = bot - (avg[i] / 100f) * ph;
                if (prev) c.drawLine(px, py, x, y, line);
                px = x; py = y; prev = true;
            }
            for (int i = 0; i < n; i++) {
                if (cnt[i] <= 0 || avg[i] <= 0) continue;
                float x = (i + 0.5f) / n * w;
                float y = bot - (avg[i] / 100f) * ph;
                ring.setColor(cardColor);
                c.drawCircle(x, y, dp(getContext(), 4.6f), ring);
                dot.setColor(Palette.stress(Palette.stressLevel(avg[i])));
                c.drawCircle(x, y, dp(getContext(), 3.4f), dot);
            }
            labelP.setTextSize(dp(getContext(), 9));
            int[] marks = n <= 2 ? new int[]{0, n - 1} : new int[]{0, n / 2, n - 1};
            for (int m : marks) {
                if (m < 0 || m >= n) continue;
                float x = (m + 0.5f) / n * w;
                String lab = new SimpleDateFormat("M/d", Locale.ROOT).format(new Date(days[m]));
                if (m == 0) { labelP.setTextAlign(Paint.Align.LEFT); c.drawText(lab, dp(getContext(), 1), h - dp(getContext(), 2), labelP); }
                else if (m == n - 1) { labelP.setTextAlign(Paint.Align.RIGHT); c.drawText(lab, w - dp(getContext(), 1), h - dp(getContext(), 2), labelP); }
                else { labelP.setTextAlign(Paint.Align.CENTER); c.drawText(lab, x, h - dp(getContext(), 2), labelP); }
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int n = days.length;
            if (n <= 0 || getWidth() <= 0) return super.onTouchEvent(e);
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); return true; }
            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                if (Math.abs(e.getX() - downX) <= slop && Math.abs(e.getY() - downY) <= slop) {
                    int idx = Math.max(0, Math.min(n - 1, (int) (e.getX() / getWidth() * n)));
                    if (onDay != null) onDay.onDay(idx, days[idx]);
                }
                return true;
            }
            return true;
        }
    }

    /* ══ ★0.1.22 T5 近 7 天步数柱 + 目标线 ═══════════════════════════════════════════ */
    static final class DayBarsView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint goalP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int color, subColor, inkColor;
        private int[] vals = new int[7];
        private String[] labels = new String[7];
        private int goal = 8000;
        private int selIdx = 6;

        DayBarsView(Context c, int color, int subColor, int inkColor) {
            super(c);
            this.color = color; this.subColor = subColor; this.inkColor = inkColor;
            goalP.setStyle(Paint.Style.STROKE);
            goalP.setStrokeWidth(Math.max(1f, dp(c, 1)));
            goalP.setPathEffect(new DashPathEffect(new float[]{dp(c, 3), dp(c, 3)}, 0));
            goalP.setColor(alpha(subColor, 0.65f));
            labelP.setColor(subColor);
        }

        void setData(int[] vals, String[] labels, int goal, int selIdx) {
            this.vals = vals == null ? new int[7] : vals;
            this.labels = labels == null ? new String[0] : labels;
            this.goal = goal > 0 ? goal : 8000;
            this.selIdx = selIdx;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            int n = vals.length;
            if (w <= 0 || h <= 0 || n <= 0) return;
            float labelH = dp(getContext(), 13);
            float bot = h - labelH, top = dp(getContext(), 2);
            float ph = Math.max(1f, bot - top);
            int max = goal;
            for (int v : vals) max = Math.max(max, v);
            float scaleMax = Math.max(1f, max * 1.05f);

            float goalY = bot - (goal / scaleMax) * ph;
            c.drawLine(0, goalY, w, goalY, goalP);
            labelP.setTextSize(dp(getContext(), 8.5f));
            labelP.setTextAlign(Paint.Align.RIGHT);
            labelP.setColor(alpha(subColor, 0.85f));
            String gt = "目标 " + String.format(Locale.ROOT, "%,d", goal);
            float ly = goalY > top + dp(getContext(), 10) ? goalY - dp(getContext(), 2) : goalY + dp(getContext(), 9);
            c.drawText(gt, w - dp(getContext(), 2), ly, labelP);

            float slot = w / (float) n;
            float barW = slot * 0.62f;
            float rad = dp(getContext(), 2);
            for (int i = 0; i < n; i++) {
                if (vals[i] > 0) {
                    float bh = Math.max(dp(getContext(), 1), vals[i] / scaleMax * ph);
                    float x = i * slot + (slot - barW) / 2f;
                    p.setColor(i == selIdx ? color : alpha(color, 0.76f));
                    c.drawRoundRect(new RectF(x, bot - bh, x + barW, bot), rad, rad, p);
                }
                String lab = i < labels.length && labels[i] != null ? labels[i] : "";
                labelP.setColor(i == selIdx ? inkColor : subColor);
                labelP.setTextAlign(Paint.Align.CENTER);
                c.drawText(lab, i * slot + slot / 2f, h - dp(getContext(), 1), labelP);
            }
        }
    }
}

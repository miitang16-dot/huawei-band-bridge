package io.github.bandbridge;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import io.github.bandbridge.core.BandSession;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * 「健康」页 —— a native copy of the Nexus health page (3.307): a hero banner, six tiles
 * (heart rate / SpO2 / steps / rest / sleep / stress), then today's heart rate line, last night's
 * sleep stages, stress + emotion timelines and today's steps per hour.
 *
 * <p>Plain {@link View}s and {@link Charts} (Canvas) only — the project does not use libraries.
 * The page uses the deep (dark) palette on purpose: the Nexus health page she asked it to match is
 * the dark one. The main screen keeps following the system theme.</p>
 *
 * <p>Reads the local stores only ({@link HealthData}); no protocol code here, nothing is invented.
 * With no data every block says 「还没同步过 —— 点上面『立即同步』」.</p>
 *
 * <p>Not verified on a device: layout, charts and the post-sync redraw.</p>
 */
public class HealthActivity extends Activity {

    private final Handler h = new Handler(Looper.getMainLooper());
    private int ink, sub, card, bg, stroke, accent, track;
    private Ui ui;
    private Ui.Screen screen;
    private float density;

    private final BandService.Ui myUi = () -> h.post(this::refresh);

    /* hero */
    private TextView heroDate, heroLine, heroBatt, heroData, syncTxt, pillTxt;
    private Charts.DotView pillDot;

    /* tiles */
    private TextView hrVal, hrSub, spoVal, spoSub, stepVal, stepSub, sleepVal, sleepSub;
    private TextView stressVal, stressChip, stressSub, emoVal, emoSub;
    private Charts.PanelBg stressBg, emoBg;
    private int stressTint = -1, emoTint = -1;
    private Charts.SparkView hrSpark;
    private Charts.MiniBarView stepBar;
    private Charts.SleepStageView sleepStages;
    private Charts.OrbView emoOrb;

    /* ★0.1.22 day bar (last 10 days; same as Nexus BandHistory) */
    private LinearLayout dayRow;
    private TextView[] dayChips = new TextView[10];
    private long[] dayKeys = new long[10];
    private long selDayStart;
    private HealthData last;

    /* sections — 心率 / 血氧（T1/T2 可滑动时间轴 + 窗口统计）*/
    private TextView hrStats, hrWinStats, hrEmpty, sleepStats, sleepEmpty, sleepLegendWrap;
    private LinearLayout hrCtrlBar, spoCtrlBar;
    private TextView[] hrWinBtns = new TextView[3], spoWinBtns = new TextView[3];
    private final int[] winBtnVals = { 60, 180, 1440 };
    private Charts.TimelineView hrChart, spoChart;
    private long hrWinFrom, hrWinTo, spoWinFrom, spoWinTo;
    private int hrWinMin = 60, spoWinMin = 60;
    private TextView spoStats, spoWinStats, spoEmpty, spoNote;
    /* 心率区间（T4）*/
    private LinearLayout hrZoneWrap;
    private int zoneSel = -1;
    /* 睡眠（T3）*/
    private TextView sleepEnds;
    private Charts.SleepDetailView sleepBar;
    private LinearLayout sleepWeekWrap;
    /* 压力与情绪（T6 趋势 + 当天）*/
    private TextView stressStats, stressEmpty, stressLegendWrap, emoStats, emoEmpty;
    private Charts.StressTimelineView stressChart;
    private Charts.EmotionStripView emoStrip;
    private LinearLayout stressDist;
    private Charts.TrendLineView trendChart;
    private TextView[] trendBtns = new TextView[2];
    private TextView trendStats, trendEmoLegend;
    private LinearLayout trendEmoBar;
    private int trendDays = 7;
    /* 步数（T5 目标 + 近 7 天）*/
    private TextView stepsTotal, stepsGoalTxt, stepsWeekTxt, stepsEmpty;
    private Charts.MiniBarView stepGoalBar;
    private Charts.HourBarsView stepBars;
    private Charts.DayBarsView stepWeek;
    private LinearLayout stressAxis, emoAxis, stepsAxis;

    private volatile boolean loading;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        density = getResources().getDisplayMetrics().density;
        ui = new Ui(this);
        ink = ui.t.ink; sub = ui.t.sub; card = ui.t.surface; bg = ui.t.bg; stroke = ui.t.line; accent = ui.t.accent;
        track = ui.t.track;

        // edge to edge: the top bar sits below the status bar, the list ends above the nav bar
        screen = ui.screen();
        ui.barTitle(screen, "健康", true);
        LinearLayout col = screen.body;
        selDayStart = HealthData.dayStart(System.currentTimeMillis());

        buildHero(col);
        buildTiles(col);
        buildDayBar(col);
        buildHrSection(col);
        buildSpoSection(col);
        buildSleepSection(col);
        buildMoodSection(col);
        buildStepsSection(col);

        TextView foot = tv("数据只在本机，不上传。手环大约每分钟记一格，不是实时；"
                + "手环自带的情绪页要华为运动健康才显示，这里的是同一份原始数据。", 11, sub, false);
        foot.setLineSpacing(0, 1.5f);
        foot.setPadding(dp(2), dp(14), dp(2), 0);
        col.addView(foot);
    }

    /* ── lifecycle ─────────────────────────────────────────────────────────── */

    @Override protected void onResume() {
        super.onResume();
        BandService.ui = myUi;
        refresh();
        h.postDelayed(tick, 5000);
    }

    @Override protected void onPause() {
        super.onPause();
        if (BandService.ui == myUi) BandService.ui = null;
        h.removeCallbacks(tick);
    }

    private final Runnable tick = new Runnable() { @Override public void run() { refresh(); h.postDelayed(this, 5000); } };

    /** Load on a worker thread (the stores are JSON files), then repaint on the UI thread. */
    private void refresh() {
        if (loading) return;
        loading = true;
        final BandSession session = BandService.instance == null ? null : BandService.instance.session;
        final boolean running = BandService.instance != null;
        new Thread(() -> {
            HealthData d;
            try {
                d = HealthData.load(HealthActivity.this, session, selDayStart);
                d.serviceRunning = running;
            } catch (Throwable t) {
                d = null;
            }
            final HealthData data = d;
            runOnUiThread(() -> {
                loading = false;
                if (data != null) { apply(data); ui.repaint(screen); }
            });
        }, "band-health").start();
    }

    /* ── build ─────────────────────────────────────────────────────────────── */

    private void buildHero(LinearLayout col) {
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(16), dp(16), dp(16), dp(12));
        Charts.PanelBg heroBg = new Charts.PanelBg(card, stroke, 1, 20, density);
        heroBg.setHeroTints(Charts.Palette.HR, Charts.Palette.SLEEP);
        hero.setBackground(heroBg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
        hlp.topMargin = dp(8);
        col.addView(hero, hlp);

        LinearLayout top = row();
        top.setGravity(Gravity.TOP);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        heroDate = tv("", 12, sub, false);
        heroLine = tv("", 16, ink, true);
        heroLine.setLineSpacing(0, 1.4f);
        heroLine.setPadding(0, dp(4), 0, 0);
        left.addView(heroDate);
        left.addView(heroLine);
        top.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout pill = row();
        pill.setPadding(dp(10), dp(5), dp(10), dp(5));
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setColor(ui.t.surface2);
        chipBg.setCornerRadius(dp(999));
        chipBg.setStroke(dp(1), stroke);
        pill.setBackground(chipBg);
        pillDot = new Charts.DotView(this);
        pill.addView(pillDot, dp(7), dp(7));
        pillTxt = tv("", 11, ink, true);
        pillTxt.setPadding(dp(6), 0, 0, 0);
        pill.addView(pillTxt);
        pill.setOnClickListener(v -> {
            BandService s = BandService.instance;
            if (s == null || s.session == null || !s.session.isReady()) {
                startActivity(new Intent(this, MainActivity.class));
                finish();
            }
        });
        top.addView(pill, new LinearLayout.LayoutParams(-2, -2));
        hero.addView(top);

        LinearLayout bottom = row();
        bottom.setPadding(0, dp(12), 0, 0);
        heroBatt = tv("", 11, sub, false);
        heroData = tv("", 11, sub, false);
        heroData.setPadding(dp(12), 0, 0, 0);
        bottom.addView(heroBatt);
        bottom.addView(heroData);
        bottom.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        syncTxt = pillText("同步");
        syncTxt.setBackground(pillBg(Color.argb(56, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Color.argb(120, Color.red(accent), Color.green(accent), Color.blue(accent))));
        syncTxt.setOnClickListener(v -> doSync());
        bottom.addView(syncTxt);
        hero.addView(bottom);
    }

    private void buildTiles(LinearLayout col) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        col.addView(tileRow(tile(Charts.Palette.HR, "心率"), tile(Charts.Palette.SPO, "血氧")), lp);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(-1, -2);
        lp2.topMargin = dp(10);
        col.addView(tileRow(tile(Charts.Palette.STEP, "步数"), tile(Charts.Palette.SLEEP, "睡眠")), lp2);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(-1, -2);
        lp3.topMargin = dp(10);
        col.addView(tileRow(tile(0xFFC9C3C6, "压力"), tile(0xFFC9C3C6, "情绪")), lp3);
    }

    private LinearLayout tileRow(LinearLayout a, LinearLayout b) {
        LinearLayout r = row();
        r.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(112), 1f);
        lp.rightMargin = dp(5);
        r.addView(a, lp);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(112), 1f);
        lp2.leftMargin = dp(5);
        r.addView(b, lp2);
        return r;
    }

    /** One overview tile; tint 14% from the top-left, like Nexus .hv-tile::before. */
    private LinearLayout tile(int tintColor, String title) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(dp(12), dp(12), dp(12), dp(10));
        Charts.PanelBg bgd = new Charts.PanelBg(card, stroke, 1, 16, density);
        bgd.setTileTint(tintColor, 0.14f);
        t.setBackground(bgd);

        LinearLayout tr = row();
        Charts.DotView dot = new Charts.DotView(this);
        dot.setColor(tintColor, false);
        tr.addView(dot, dp(6), dp(6));
        TextView lab = tv(title, 12, sub, true);
        lab.setPadding(dp(6), 0, 0, 0);
        tr.addView(lab);
        t.addView(tr);

        switch (title) {
            case "心率":
                hrVal = bigValue();
                t.addView(hrVal);
                hrSpark = new Charts.SparkView(this);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(22));
                slp.topMargin = dp(2);
                t.addView(hrSpark, slp);
                t.addView(spacer());
                hrSub = tv("", 11, sub, false);
                t.addView(hrSub);
                break;
            case "血氧":
                spoVal = bigValue();
                t.addView(spoVal);
                t.addView(spacer());
                spoSub = tv("", 11, sub, false);
                t.addView(spoSub);
                break;
            case "步数":
                stepVal = bigValue();
                t.addView(stepVal);
                stepBar = new Charts.MiniBarView(this);
                stepBar.setColors(Charts.Palette.STEP, track);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(6));
                blp.topMargin = dp(6);
                t.addView(stepBar, blp);
                t.addView(spacer());
                stepSub = tv("", 11, sub, false);
                t.addView(stepSub);
                break;
            case "睡眠":
                sleepVal = bigValue();
                t.addView(sleepVal);
                sleepStages = new Charts.SleepStageView(this);
                LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(-1, dp(6));
                stlp.topMargin = dp(6);
                t.addView(sleepStages, stlp);
                t.addView(spacer());
                sleepSub = tv("", 11, sub, false);
                t.addView(sleepSub);
                break;
            case "压力":
                stressBg = bgd;
                LinearLayout vr = row();
                stressVal = bigValue();
                vr.addView(stressVal);
                stressChip = tv("", 11, ink, true);
                stressChip.setPadding(dp(7), dp(2), dp(7), dp(2));
                stressChip.setVisibility(View.GONE);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
                clp.leftMargin = dp(6);
                clp.gravity = Gravity.CENTER_VERTICAL;
                vr.addView(stressChip, clp);
                t.addView(vr);
                t.addView(spacer());
                stressSub = tv("", 11, sub, false);
                t.addView(stressSub);
                break;
            default:   // 情绪
                emoBg = bgd;
                LinearLayout er = row();
                emoOrb = new Charts.OrbView(this);
                LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(dp(22), dp(22));
                olp.rightMargin = dp(7);
                er.addView(emoOrb, olp);
                emoVal = tv("", 21, ink, true);
                er.addView(emoVal);
                t.addView(er);
                t.addView(spacer());
                emoSub = tv("", 11, sub, false);
                t.addView(emoSub);
                break;
        }
        return t;
    }

    private View spacer() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1f));
        return v;
    }

    /* ── ★0.1.22 日期条（最近 10 天，跟 Nexus BandHistory 一样：今天 / 昨天 / 周X）── */

    private void buildDayBar(LinearLayout col) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        dayRow = new LinearLayout(this);
        dayRow.setOrientation(LinearLayout.HORIZONTAL);
        long t0 = HealthData.dayStart(System.currentTimeMillis());
        String[] wk = {"日", "一", "二", "三", "四", "五", "六"};
        for (int i = 0; i < 10; i++) {
            final long ds = t0 - i * HealthData.DAY_MS;
            dayKeys[i] = ds;
            Calendar cc = Calendar.getInstance();
            cc.setTimeInMillis(ds);
            String top = i == 0 ? "今天" : i == 1 ? "昨天" : "周" + wk[cc.get(Calendar.DAY_OF_WEEK) - 1];
            String bot = (cc.get(Calendar.MONTH) + 1) + "/" + cc.get(Calendar.DAY_OF_MONTH);
            TextView chip = new TextView(this);
            SpannableStringBuilder sb = new SpannableStringBuilder();
            span(sb, top, 12, ink, true);
            sb.append("\n");
            span(sb, bot, 10, sub, false);
            chip.setText(sb);
            chip.setGravity(Gravity.CENTER);
            chip.setIncludeFontPadding(false);
            chip.setLineSpacing(0, 1.15f);
            chip.setPadding(dp(8), dp(6), dp(8), dp(6));
            chip.setMinWidth(dp(48));
            chip.setOnClickListener(v -> selectDay(ds));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(6);
            dayRow.addView(chip, lp);
            dayChips[i] = chip;
        }
        hs.addView(dayRow);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
        hlp.topMargin = dp(12);
        col.addView(hs, hlp);
        paintDayChips();
    }

    private void paintDayChips() {
        for (int i = 0; i < dayChips.length; i++) {
            TextView t = dayChips[i];
            if (t == null) continue;
            boolean on = dayKeys[i] == selDayStart;
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(dp(12));
            g.setColor(on ? alpha(accent, 0.18f) : card);
            g.setStroke(dp(1), on ? alpha(accent, 0.46f) : stroke);
            t.setBackground(g);
        }
    }

    private void selectDay(long ds) {
        selDayStart = ds;
        paintDayChips();
        refresh();
    }

    private TextView chip(String s) {
        TextView t = tv(s, 11, sub, false);
        t.setPadding(dp(8), dp(3), dp(8), dp(3));
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private void styleChip(TextView t, boolean on) {
        if (t == null) return;
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(999));
        g.setColor(on ? alpha(accent, 0.18f) : card);
        g.setStroke(dp(1), on ? alpha(accent, 0.46f) : stroke);
        t.setBackground(g);
        t.setTextColor(on ? ink : sub);
        t.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private void paintWinBtns(TextView[] btns, Charts.TimelineView chart) {
        int cur = chart == null ? 60 : chart.windowMinutes();
        for (int i = 0; i < btns.length; i++) styleChip(btns[i], winBtnVals[i] == cur);
    }

    private LinearLayout buildWinBar(TextView[] btns, boolean spo) {
        LinearLayout bar = row();
        bar.setPadding(0, dp(8), 0, 0);
        TextView stat = tv("", 11.5f, sub, false);
        if (spo) spoWinStats = stat; else hrWinStats = stat;
        bar.addView(stat, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        String[] labs = {"1 小时", "3 小时", "全天"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView b = chip(labs[i]);
            b.setOnClickListener(v -> {
                Charts.TimelineView cv = spo ? spoChart : hrChart;
                if (cv == null) return;
                cv.setWindow(winBtnVals[idx]);
                paintWinBtns(btns, cv);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = dp(4);
            seg.addView(b, lp);
            btns[i] = b;
        }
        bar.addView(seg);
        paintWinBtns(btns, spo ? spoChart : hrChart);
        return bar;
    }

    private void buildHrSection(LinearLayout col) {
        LinearLayout c = card();
        addCardTitle(c, "心率", "每分钟一格 · 可左右滑");
        hrStats = tv("", 12, sub, false);
        hrStats.setPadding(0, dp(4), 0, 0);
        c.addView(hrStats);

        hrCtrlBar = buildWinBar(hrWinBtns, false);
        c.addView(hrCtrlBar);
        hrChart = new Charts.TimelineView(this, true, Charts.Palette.HR, stroke, card, sub, ink);
        hrChart.setListener((v, from, to, wm) -> {
            hrWinFrom = from; hrWinTo = to; hrWinMin = wm;
            applyHrWindowStats();
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, dp(118));
        clp.topMargin = dp(6);
        c.addView(hrChart, clp);
        hrEmpty = emptyText();
        c.addView(hrEmpty);

        /* ★0.1.22 T4 心率区间（按生日算 HRmax，五档时长条，点一档看是哪些小时）*/
        hrZoneWrap = new LinearLayout(this);
        hrZoneWrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams zlp = new LinearLayout.LayoutParams(-1, -2);
        zlp.topMargin = dp(10);
        c.addView(hrZoneWrap, zlp);

        col.addView(wrap(c));
    }

    private void buildSpoSection(LinearLayout col) {
        LinearLayout c = card();
        addCardTitle(c, "血氧", "手环定时测 · 可左右滑");
        spoStats = tv("", 12, sub, false);
        spoStats.setPadding(0, dp(4), 0, 0);
        c.addView(spoStats);
        spoCtrlBar = buildWinBar(spoWinBtns, true);
        c.addView(spoCtrlBar);
        spoChart = new Charts.TimelineView(this, false, Charts.Palette.SPO, stroke, card, sub, ink);
        spoChart.setListener((v, from, to, wm) -> {
            spoWinFrom = from; spoWinTo = to; spoWinMin = wm;
            applySpoWindowStats();
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, dp(118));
        clp.topMargin = dp(6);
        c.addView(spoChart, clp);
        spoEmpty = emptyText();
        c.addView(spoEmpty);
        spoNote = tv("一个点是手环测的一次，什么时候测由手环自己决定；小圈是全天最低点", 11.5f, sub, false);
        spoNote.setPadding(0, dp(4), 0, 0);
        c.addView(spoNote);
        col.addView(wrap(c));
    }

    private void buildSleepSection(LinearLayout col) {
        LinearLayout c = card();
        addCardTitle(c, "睡眠", "科学睡眠 · 每分钟阶段");
        sleepStats = tv("", 12, sub, false);
        sleepStats.setPadding(0, dp(4), 0, 0);
        c.addView(sleepStats);
        sleepEnds = tv("", 11.5f, sub, false);
        sleepEnds.setPadding(0, dp(8), 0, dp(2));
        c.addView(sleepEnds);
        sleepBar = new Charts.SleepDetailView(this, Charts.Palette.SLEEP, track, card, stroke, sub, ink, true);
        c.addView(sleepBar, new LinearLayout.LayoutParams(-1, dp(66)));
        sleepLegendWrap = tv("", 12, sub, false);
        sleepLegendWrap.setLineSpacing(dp(3), 1.3f);
        sleepLegendWrap.setPadding(0, dp(8), 0, 0);
        c.addView(sleepLegendWrap);
        sleepWeekWrap = new LinearLayout(this);
        sleepWeekWrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, -2);
        wlp.topMargin = dp(10);
        c.addView(sleepWeekWrap, wlp);
        sleepEmpty = emptyText();
        c.addView(sleepEmpty);
        col.addView(wrap(c));
    }

    private void buildMoodSection(LinearLayout col) {
        LinearLayout c = card();
        addCardTitle(c, "压力与情绪", "手环自测");

        /* ★0.1.22 T6 最近 7 / 30 天趋势：日均压力折线 + 情绪三档天数占比；点一天回单日卡片 */
        c.addView(subLabel("最近趋势"));
        LinearLayout tr = row();
        trendStats = tv("", 12, sub, false);
        tr.addView(trendStats, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout tseg = new LinearLayout(this);
        tseg.setOrientation(LinearLayout.HORIZONTAL);
        String[] tlabs = {"7 天", "30 天"};
        for (int i = 0; i < 2; i++) {
            final int days = i == 0 ? 7 : 30;
            TextView b = chip(tlabs[i]);
            b.setOnClickListener(v -> { trendDays = days; paintTrendBtns(); renderTrend(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = dp(4);
            tseg.addView(b, lp);
            trendBtns[i] = b;
        }
        tr.addView(tseg);
        c.addView(tr);
        paintTrendBtns();
        trendChart = new Charts.TrendLineView(this, card, sub);
        trendChart.setOnDay((idx, ds) -> selectDay(ds));
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(-1, dp(86));
        tclp.topMargin = dp(6);
        c.addView(trendChart, tclp);
        trendEmoBar = new LinearLayout(this);
        trendEmoBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams eblp = new LinearLayout.LayoutParams(-1, dp(8));
        eblp.topMargin = dp(8);
        c.addView(trendEmoBar, eblp);
        trendEmoLegend = tv("", 12, sub, false);
        trendEmoLegend.setPadding(0, dp(6), 0, 0);
        c.addView(trendEmoLegend);
        TextView tnote = tv("情绪按天：取当天记录里出现最多的那一档", 10.5f, sub, false);
        tnote.setAlpha(0.75f);
        tnote.setPadding(0, dp(2), 0, 0);
        c.addView(tnote);

        TextView lab1 = subLabel("压力");
        c.addView(lab1);
        stressStats = tv("", 12, sub, false);
        c.addView(stressStats);
        stressChart = new Charts.StressTimelineView(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, dp(84));
        clp.topMargin = dp(8);
        c.addView(stressChart, clp);
        stressAxis = axis("0:00", "6:00", "12:00", "18:00", "24:00");
        c.addView(stressAxis);
        stressDist = new LinearLayout(this);
        stressDist.setOrientation(LinearLayout.HORIZONTAL);
        stressDist.setBackground(rounded(track, 999));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(8));
        dlp.topMargin = dp(8);
        c.addView(stressDist, dlp);
        stressLegendWrap = tv("", 12, sub, false);
        stressLegendWrap.setPadding(0, dp(8), 0, 0);
        c.addView(stressLegendWrap);
        stressEmpty = emptyText();
        c.addView(stressEmpty);

        c.addView(subLabel("情绪"));
        emoStats = tv("", 12, sub, false);
        c.addView(emoStats);
        emoStrip = new Charts.EmotionStripView(this);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, dp(22));
        elp.topMargin = dp(8);
        c.addView(emoStrip, elp);
        emoAxis = axis("0:00", "6:00", "12:00", "18:00", "24:00");
        c.addView(emoAxis);
        emoEmpty = emptyText();
        c.addView(emoEmpty);

        col.addView(wrap(c));
    }

    private void buildStepsSection(LinearLayout col) {
        LinearLayout c = card();
        addCardTitle(c, "步数", "每小时 · 近 7 天");
        stepsTotal = tv("", 12, sub, false);
        stepsTotal.setPadding(0, dp(4), 0, 0);
        c.addView(stepsTotal);
        /* ★0.1.22 T5 目标进度（目标 8,000；跟概览共用）*/
        stepsGoalTxt = tv("", 12, sub, false);
        stepsGoalTxt.setPadding(0, dp(6), 0, dp(4));
        c.addView(stepsGoalTxt);
        stepGoalBar = new Charts.MiniBarView(this);
        stepGoalBar.setColors(Charts.Palette.STEP, track);
        c.addView(stepGoalBar, new LinearLayout.LayoutParams(-1, dp(6)));
        stepBars = new Charts.HourBarsView(this);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(48));
        blp.topMargin = dp(10);
        c.addView(stepBars, blp);
        stepsAxis = axis("0", "6", "12", "18", "24");
        c.addView(stepsAxis);
        stepsEmpty = emptyText();
        c.addView(stepsEmpty);
        /* 近 7 天柱状 + 目标线 */
        stepsWeekTxt = tv("", 12, sub, false);
        stepsWeekTxt.setPadding(0, dp(12), 0, dp(2));
        c.addView(stepsWeekTxt);
        stepWeek = new Charts.DayBarsView(this, Charts.Palette.STEP, sub, ink);
        c.addView(stepWeek, new LinearLayout.LayoutParams(-1, dp(74)));
        col.addView(wrap(c));
    }

    /* ── apply ─────────────────────────────────────────────────────────────── */

    private void apply(HealthData d) {
        last = d;
        heroDate.setText(dateText(d.dayStartMs));
        paintDayChips();

        StringBuilder bits = new StringBuilder();
        if (d.hasSleep) bits.append("睡了 ").append(hmShort(d.sleepTotalMin));
        if (d.stepsToday > 0) { if (bits.length() > 0) bits.append(" · "); bits.append("走了 ").append(String.format(Locale.ROOT, "%,d", d.stepsToday)).append(" 步"); }
        if (d.stressScore > 0) { if (bits.length() > 0) bits.append(" · "); bits.append("压力").append(Charts.Palette.stressText(d.stressScore)); }
        if (d.emoCode > 0) { if (bits.length() > 0) bits.append(" · "); bits.append("心情").append(emoText(d.emoCode)); }
        if (bits.length() == 0) bits.append(d.isToday ? (d.anything ? "今天的数据还在路上" : "还没同步过 —— 点上面「立即同步」")
                : (d.anything ? "这一天没有摘要" : "还没同步过 —— 点上面「立即同步」"));
        heroLine.setText(bits.toString());

        if (!d.serviceRunning) {
            pillDot.setColor(0xFFC9C3C6, false);
            pillTxt.setText("手环没连");
        } else if (!d.connected) {
            pillDot.setColor(Charts.Palette.L3, true);
            pillTxt.setText("连接中…");
        } else {
            pillDot.setColor(0xFF6FC497, true);
            pillTxt.setText(d.model.isEmpty() ? "手环已连接" : d.model + " 已连接");
        }
        heroBatt.setText(d.battery >= 0 ? "电量 " + d.battery + "%" : "");
        heroBatt.setVisibility(d.battery >= 0 ? View.VISIBLE : View.GONE);
        heroData.setText(d.lastDataMs > 0 ? "数据到 " + hhmm(d.lastDataMs) : "还没有数据");
        boolean canSync = d.serviceRunning && d.connected;
        syncTxt.setAlpha(canSync ? 1f : 0.45f);

        /* heart rate */
        if (d.hasHr) {
            setValue(hrVal, String.valueOf(d.hr), "次/分");
            hrSub.setText(hhmm(d.hrAtMs) + (d.restingHr > 0 ? " · 静息 " + d.restingHr : ""));
            hrSpark.setData(d.hrSpark, Charts.Palette.HR);
        } else {
            hrVal.setText("—");
            hrSub.setText(emptyTileText(d));
            hrSpark.setData(new int[0], Charts.Palette.HR);
        }

        /* SpO2 */
        if (d.spo > 0) {
            setValue(spoVal, String.valueOf(d.spo), "%");
            spoSub.setText(hhmm(d.spoAtMs) + " 测的" + (d.spoMin > 0 && d.spoCount > 1 ? " · 最低 " + d.spoMin + "%" : ""));
        } else {
            spoVal.setText("—");
            spoSub.setText(emptyTileText(d));
        }

        /* steps */
        if (d.stepsToday > 0) {
            int goal = BandService.stepGoal(this);
            setValue(stepVal, String.format(Locale.ROOT, "%,d", d.stepsToday), "步");
            stepBar.setFraction(d.stepsToday / (float) goal);
            stepSub.setText("目标 " + String.format(Locale.ROOT, "%,d", goal));
        } else {
            stepVal.setText("—");
            stepBar.setFraction(0);
            stepSub.setText(emptyTileText(d));
        }

        /* sleep */
        if (d.hasSleep) {
            String[] hm = hmParts(d.sleepTotalMin);
            setValue(sleepVal, hm[0], "时", hm[1], "分");
            sleepStages.setData(d.sleepFallMs, d.sleepWakeMs, d.sleepRunStart, d.sleepRunMin, d.sleepRunCode,
                    Charts.Palette.SLEEP, track, true);
            sleepSub.setText(hhmm(d.sleepFallMs) + "→" + hhmm(d.sleepWakeMs) + (d.sleepScore > 0 ? " · " + d.sleepScore + " 分" : "")
                    + (d.sleepNapMin > 0 ? " · 小睡 " + hmShort(d.sleepNapMin) : ""));
        } else {
            sleepVal.setText("—");
            sleepStages.setData(0, 0, new long[0], new int[0], new int[0],
                    Charts.Palette.SLEEP, track, true);
            sleepSub.setText(d.isToday ? "昨晚没有记录" : "这一天没有记录");
        }

        /* stress */
        if (d.stressScore > 0) {
            int color = Charts.Palette.stress(d.stressLevel);
            stressVal.setText(String.valueOf(d.stressScore));
            stressChip.setText(Charts.Palette.stressText(d.stressScore));
            stressChip.setVisibility(View.VISIBLE);
            stressChip.setBackground(rounded(alpha(color, 0.40f), 999));
            if (d.stressLevel != stressTint) { stressBg.setTileTint(color, 0.14f); stressTint = d.stressLevel; }
            stressSub.setText(hhmm(d.stressAtMs) + " 测的");
        } else {
            stressVal.setText("—");
            stressChip.setVisibility(View.GONE);
            if (stressTint != 0) { stressBg.setTileTint(0xFFC9C3C6, 0.14f); stressTint = 0; }
            stressSub.setText(d.calibrated ? (d.isToday ? "今天还没有" : "这一天没有") : "还没校准");
        }

        /* emotion */
        if (d.emoCode > 0) {
            int color = Charts.Palette.emotion(d.emoCode);
            emoOrb.setColor(color);
            emoVal.setText(emoText(d.emoCode));
            emoSub.setText(hhmm(d.emoAtMs) + (d.emoValence >= 0 ? " · 愉悦度 " + d.emoValence : ""));
            if (d.emoCode != emoTint) { emoBg.setTileTint(color, 0.14f); emoTint = d.emoCode; }
        } else {
            emoOrb.setColor(0);
            emoVal.setText("—");
            emoSub.setText("还没有");
            if (emoTint != 0) { emoBg.setTileTint(0xFFC9C3C6, 0.14f); emoTint = 0; }
        }

        applyHrSection(d);
        applySpoSection(d);
        applySleepSection(d);
        applyMoodSection(d);
        applyStepsSection(d);
    }

    private static String winName(int wm) { return wm == 60 ? "这一小时" : wm == 180 ? "这 3 小时" : "全天"; }

    private void applyHrSection(HealthData d) {
        boolean has = d.hrCount > 0;
        show(hrStats, has); show(hrCtrlBar, has); show(hrChart, has); show(hrEmpty, !has);
        if (!has) { hrEmpty.setText(emptySectionText(d)); applyZones(d); return; }
        hrStats.setText(stats("最高", String.valueOf(d.hrMax), "最低", String.valueOf(d.hrMin),
                "平均", String.valueOf(d.hrAvg), "静息", d.restingHr > 0 ? String.valueOf(d.restingHr) : "—",
                "格数", String.valueOf(d.hrCount)));
        hrChart.setData(d.dayStartMs, d.dayEndMs, d.nowMs, d.hrT, d.hrV, d.restingHr);
        paintWinBtns(hrWinBtns, hrChart);
        applyZones(d);
    }

    /** ★0.1.22 T1 当前窗口的这行小字（跟着左右滑的窗口走，不是全天）*/
    private void applyHrWindowStats() {
        HealthData d = last;
        if (d == null || hrWinStats == null) return;
        String name = winName(hrWinMin);
        int mn = 999, mx = 0, sum = 0, n = 0;
        for (int i = 0; i < Math.min(d.hrT.length, d.hrV.length); i++) {
            long tm = d.hrT[i]; int val = d.hrV[i];
            if (val <= 0 || tm < hrWinFrom || tm >= hrWinTo) continue;
            mn = Math.min(mn, val); mx = Math.max(mx, val); sum += val; n++;
        }
        if (n == 0) hrWinStats.setText(name + " · 这一段没有记录");
        else hrWinStats.setText(name + " · 最高 " + mx + " · 最低 " + mn + " · 平均 " + Math.round(sum / (float) n)
                + (d.restingHr > 0 ? " · 静息 " + d.restingHr : ""));
    }

    private void applySpoWindowStats() {
        HealthData d = last;
        if (d == null || spoWinStats == null) return;
        String name = winName(spoWinMin);
        int mn = 999, mx = 0, sum = 0, n = 0;
        for (int i = 0; i < Math.min(d.spoT.length, d.spoV.length); i++) {
            long tm = d.spoT[i]; int val = d.spoV[i];
            if (val <= 0 || tm < spoWinFrom || tm >= spoWinTo) continue;
            mn = Math.min(mn, val); mx = Math.max(mx, val); sum += val; n++;
        }
        if (n == 0) spoWinStats.setText(name + " · 这一段没有记录");
        else spoWinStats.setText(name + " · 最低 " + mn + "% · 平均 " + Math.round(sum / (float) n) + "% · 最高 " + mx + "% · " + n + " 次");
    }

    /** ★0.1.22 T4 心率区间（五档时长条 + 点一档看哪些小时；没填生日就说先填，不猜）*/
    private void applyZones(HealthData d) {
        if (hrZoneWrap == null) return;
        hrZoneWrap.removeAllViews();
        if (d.hrMaxHr <= 0) {
            TextView hint = tv("在「个人资料」里填上生日，就能算出心率区间（最大心率 = 220 − 年龄）。", 11.5f, sub, false);
            hint.setLineSpacing(0, 1.45f);
            hrZoneWrap.addView(hint);
            return;
        }
        TextView head = tv("心率区间", 13, ink, true);
        head.setPadding(0, dp(2), 0, dp(4));
        hrZoneWrap.addView(head);
        hrZoneWrap.addView(tv(d.profileAge + " 岁 · 按年龄估算上限 " + d.hrMaxHr + " 次/分（220 − 年龄）· 共统计 " + d.hrZoneTotal + " 分钟", 11.5f, sub, false));
        TextView hrZoneHint = tv(d.hrMaxHr + " 是按年龄算的理论最大心率，不是你测到的心跳（这一天实测最高 "
                + (d.hrCount > 0 ? d.hrMax + " 次/分" : "还没有") + "）。下面「静息」档 = 低于这个上限 50% 的时间。", 10.5f, sub, false);
        hrZoneHint.setLineSpacing(0, 1.35f);
        hrZoneHint.setPadding(0, dp(3), 0, 0);
        hrZoneWrap.addView(hrZoneHint);
        LinearLayout zbar = new LinearLayout(this);
        zbar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(8));
        blp.topMargin = dp(6);
        for (int z = 0; z < 5; z++) {
            if (d.hrZoneMin[z] <= 0) continue;
            View v = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setColor(HealthData.ZONE_COLORS[z]);
            g.setCornerRadius(dp(999));
            v.setBackground(g);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, d.hrZoneMin[z]);
            if (zbar.getChildCount() > 0) lp.leftMargin = dp(2);
            zbar.addView(v, lp);
        }
        hrZoneWrap.addView(zbar, blp);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.topMargin = dp(4);
        for (int z = 0; z < 5; z++) {
            final int zi = z;
            LinearLayout r = row();
            boolean on = zoneSel == z;
            int min = d.hrZoneMin[z];
            float pct = d.hrZoneTotal > 0 ? min * 100f / d.hrZoneTotal : 0f;
            Charts.DotView dot = new Charts.DotView(this);
            dot.setColor(HealthData.ZONE_COLORS[z], false);
            r.addView(dot, dp(8), dp(8));
            TextView name = tv(HealthData.ZONE_NAMES[z], 12, ink, on);
            name.setPadding(dp(6), 0, 0, 0);
            r.addView(name, new LinearLayout.LayoutParams(dp(34), -2));
            int loBpm = HealthData.ZONE_LO[z] <= 0f ? 0 : (int) Math.ceil(d.hrMaxHr * HealthData.ZONE_LO[z]);
            int hiBpm = HealthData.ZONE_HI[z] >= 1f ? 0 : Math.max(0, (int) Math.ceil(d.hrMaxHr * HealthData.ZONE_HI[z]) - 1);
            TextView rng = tv(hiBpm > 0 ? (loBpm + "–" + hiBpm) : (loBpm + "+"), 11, sub, false);
            r.addView(rng, new LinearLayout.LayoutParams(0, -2, 1f));
            r.addView(tv(min + " 分", 12, ink, true));
            TextView pctTv = tv(String.format(Locale.ROOT, "%.1f%%", pct), 11, sub, false);
            pctTv.setPadding(dp(8), 0, 0, 0);
            r.addView(pctTv, new LinearLayout.LayoutParams(dp(50), -2));
            if (min <= 0) r.setAlpha(0.55f);
            r.setOnClickListener(v -> { zoneSel = zoneSel == zi ? -1 : zi; applyZones(d); });
            hrZoneWrap.addView(r, rowLp);
        }
        if (zoneSel >= 0 && zoneSel < 5) {
            StringBuilder sb = new StringBuilder();
            for (int hh = 0; hh < 24; hh++) {
                int m = d.hrZoneHourMin[zoneSel][hh];
                if (m <= 0) continue;
                if (sb.length() > 0) sb.append(" · ");
                sb.append(hh).append(" 时 ").append(m).append(" 分");
            }
            TextView hrs = tv(sb.length() > 0 ? sb.toString() : "这一档这一天没有记录", 11.5f, sub, false);
            hrs.setPadding(0, dp(4), 0, 0);
            hrs.setLineSpacing(0, 1.4f);
            hrZoneWrap.addView(hrs);
        }
    }

    private void applySpoSection(HealthData d) {
        boolean has = d.spoCount > 0;
        show(spoStats, has); show(spoCtrlBar, has); show(spoChart, has); show(spoEmpty, !has); show(spoNote, has);
        if (!has) { spoEmpty.setText(emptySectionText(d)); return; }
        spoStats.setText(stats("最低", d.spoMin + "%", "平均", d.spoAvg + "%", "最高", d.spoMax + "%",
                "次数", String.valueOf(d.spoCount)));
        spoChart.setData(d.dayStartMs, d.dayEndMs, d.nowMs, d.spoT, d.spoV, 0);
        paintWinBtns(spoWinBtns, spoChart);
    }

    private void applySleepSection(HealthData d) {
        boolean has = d.hasSleep;
        show(sleepStats, has); show(sleepBar, has); show(sleepEnds, has); show(sleepLegendWrap, has);
        show(sleepWeekWrap, has); show(sleepEmpty, !has);
        if (!has) { sleepEmpty.setText(d.isToday ? "昨晚没有记录（没戴手环 / 还没同步）" : "这一天没有睡眠记录（没戴手环 / 还没同步）"); return; }
        sleepStats.setText(stats("总时长", hmShort(d.sleepTotalMin), "入睡", hhmm(d.sleepFallMs),
                "醒来", hhmm(d.sleepWakeMs), "睡眠分", d.sleepScore > 0 ? String.valueOf(d.sleepScore) : "—"));
        sleepEnds.setText("入睡 " + hhmm(d.sleepFallMs) + "    ·    醒来 " + hhmm(d.sleepWakeMs));
        sleepBar.setData(d.sleepFallMs, d.sleepWakeMs, d.sleepRunStart, d.sleepRunMin, d.sleepRunCode, d.sleepHrT, d.sleepHrV);
        SpannableStringBuilder lg = new SpannableStringBuilder();
        lg.append(legendLine(Charts.Palette.SLEEP, "深睡", hmShort(d.sleepDeepMin)));
        lg.append("    ").append(legendLine(alpha(Charts.Palette.SLEEP, 0.55f), "浅睡", hmShort(d.sleepLightMin)));
        lg.append("    ").append(legendLine(0xFF8FB7E8, "快速眼动", hmShort(d.sleepRemMin)));
        lg.append("    ").append(legendLine(0xFFF0C46A, "清醒", hmShort(d.sleepAwakeMin)));
        if (d.sleepNapMin > 0) lg.append("\n小睡 ").append(hmShort(d.sleepNapMin)).append("（").append(d.sleepNapText).append("）· 已算进总时长");
        if (d.sleepAvgHr > 0) lg.append("\n睡时平均心率 ").append(String.valueOf(d.sleepAvgHr));
        if (d.sleepMinSpo > 0) lg.append(d.sleepAvgHr > 0 ? " · " : "\n").append("睡时最低血氧 ").append(d.sleepMinSpo + "%");
        if (d.sleepAvgBreath > 0) lg.append(" · 平均呼吸 ").append(d.sleepAvgBreath + " 次/分");
        sleepLegendWrap.setText(lg);
        renderSleepWeek(d);
    }

    /** ★0.1.22 T3 最近 7 晚对比（缺的写「没有记录」，不画红、不出 NaN）*/
    private void renderSleepWeek(HealthData d) {
        sleepWeekWrap.removeAllViews();
        TextView head = tv("最近 7 晚", 12, sub, false);
        head.setPadding(0, 0, 0, dp(4));
        sleepWeekWrap.addView(head);
        for (int i = 0; i < HealthData.WEEK_DAYS; i++) {
            HealthData.NightBrief n = d.weekNights[i];
            long ds = d.weekDayStart[i];
            String shortD = new SimpleDateFormat("M/d", Locale.ROOT).format(new Date(ds));
            LinearLayout rr = new LinearLayout(this);
            rr.setOrientation(LinearLayout.VERTICAL);
            rr.setPadding(dp(6), dp(4), dp(6), dp(4));
            if (ds == d.dayStartMs) {
                GradientDrawable g = new GradientDrawable();
                g.setColor(alpha(accent, 0.10f));
                g.setCornerRadius(dp(10));
                g.setStroke(dp(1), alpha(accent, 0.30f));
                rr.setBackground(g);
            }
            if (n == null || !n.ok) {
                rr.addView(tv(shortD + "   没有记录（没戴手环 / 没同步）", 11.5f, sub, false));
            } else {
                LinearLayout top = row();
                top.addView(tv(shortD, 11.5f, ink, true));
                String info = "   " + hhmm(n.fall) + "→" + hhmm(n.wake) + "   " + hmShort(n.totalMin)
                        + (n.score > 0 ? "   " + n.score + " 分" : "") + "   深睡 " + n.deepPct + "%";
                top.addView(tv(info, 11.5f, sub, false));
                rr.addView(top);
                LinearLayout bar = new LinearLayout(this);
                bar.setOrientation(LinearLayout.HORIZONTAL);
                int[] codes = {3, 1, 2, 4};
                int[] mins = {n.deepMin, n.lightMin, n.remMin, n.awakeMin};
                for (int k = 0; k < 4; k++) {
                    if (mins[k] <= 0) continue;
                    View v = new View(this);
                    GradientDrawable g = new GradientDrawable();
                    g.setColor(sleepStageColor(codes[k]));
                    g.setCornerRadius(dp(999));
                    v.setBackground(g);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, mins[k]);
                    if (bar.getChildCount() > 0) lp.leftMargin = dp(1);
                    bar.addView(v, lp);
                }
                if (bar.getChildCount() > 0) {
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(6));
                    blp.topMargin = dp(3);
                    rr.addView(bar, blp);
                }
            }
            sleepWeekWrap.addView(rr);
        }
    }

    private int sleepStageColor(int code) {
        switch (code) {
            case 3: return Color.rgb((int) (Color.red(Charts.Palette.SLEEP) * 0.95f + 0x3A * 0.05f),
                    (int) (Color.green(Charts.Palette.SLEEP) * 0.95f + 0x2A * 0.05f),
                    (int) (Color.blue(Charts.Palette.SLEEP) * 0.95f + 0x6A * 0.05f));
            case 1: return alpha(Charts.Palette.SLEEP, 0.55f);
            case 2: return 0xFF8FB7E8;
            case 4: return 0xFFF0C46A;
            default: return alpha(Charts.Palette.SLEEP, 0.30f);
        }
    }

    private void applyMoodSection(HealthData d) {
        boolean hasStress = d.stressCount > 0;
        boolean hasEmo = d.emoStart.length > 0;
        show(stressStats, hasStress); show(stressChart, hasStress); show(stressAxis, hasStress);
        show(stressDist, hasStress); show(stressLegendWrap, hasStress);
        show(emoStats, hasEmo); show(emoStrip, hasEmo); show(emoAxis, hasEmo);
        show(stressEmpty, !hasStress);
        show(emoEmpty, !hasEmo);
        stressEmpty.setText(!d.calibrated ? "还没校准：先在主界面点「开始校准」，静坐 1 分钟"
                : (d.isToday ? "今天还没有压力记录" : "这一天没有压力记录"));
        emoEmpty.setText(d.isToday ? "今天还没有情绪记录" : "这一天没有情绪记录");

        if (hasStress) {
            stressStats.setText(stats("平均", String.valueOf(d.stressAvg), "最高", String.valueOf(d.stressMax),
                    "次数", String.valueOf(d.stressCount)));
            stressChart.setData(d.dayStartMs, d.stressT, d.stressV, card);
            String[] names = {"放松", "正常", "中等", "偏高"};
            int[] colors = {Charts.Palette.L1, Charts.Palette.L2, Charts.Palette.L3, Charts.Palette.L4};
            stressDist.removeAllViews();
            for (int i = 1; i <= 4; i++) {
                int n = d.stressDist[i];
                if (n <= 0) continue;
                View v = new View(this);
                GradientDrawable g = new GradientDrawable();
                g.setColor(colors[i - 1]);
                g.setCornerRadius(dp(999));
                v.setBackground(g);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, n);
                lp.leftMargin = dp(2);
                stressDist.addView(v, lp);
            }
            SpannableStringBuilder lg = new SpannableStringBuilder();
            for (int i = 1; i <= 4; i++) {
                if (i > 1) lg.append("    ");
                lg.append(legendLine(colors[i - 1], names[i - 1], String.valueOf(d.stressDist[i])));
            }
            stressLegendWrap.setText(lg);
        }
        if (hasEmo) {
            emoStats.setText(stats("记录", String.valueOf(d.emoStart.length),
                    "愉悦", String.valueOf(d.emoCnt[3]), "平静", String.valueOf(d.emoCnt[2]),
                    "不愉悦", String.valueOf(d.emoCnt[1])));
            emoStrip.setData(d.dayStartMs, d.emoStart, d.emoEnd, d.emoCodeArr, track);
        }
        renderTrend();
    }

    private void paintTrendBtns() {
        for (int i = 0; i < 2; i++) styleChip(trendBtns[i], (i == 0 ? 7 : 30) == trendDays);
    }

    /** ★0.1.22 T6 最近 7 / 30 天日均压力折线 + 情绪三档天数占比（压力只存 30 天）*/
    private void renderTrend() {
        HealthData d = last;
        if (d == null || trendChart == null) return;
        int N = trendDays;
        int base = HealthData.TREND_DAYS - N;
        long[] days = new long[N];
        int[] avgs = new int[N];
        int[] cnts = new int[N];
        int stressN = 0, none = 0;
        int[] emoCnt = new int[4];
        for (int i = 0; i < N; i++) {
            int gi = base + i;
            days[i] = d.trendStartMs + gi * HealthData.DAY_MS;
            avgs[i] = d.trendStressAvg[gi];
            cnts[i] = d.trendStressN[gi];
            if (cnts[i] > 0 && avgs[i] > 0) stressN++;
            int code = d.trendEmoCode[gi];
            if (code >= 1 && code <= 3) emoCnt[code]++; else none++;
        }
        trendStats.setText(stressN > 0 ? ("日均压力 · " + N + " 天") : ("最近 " + N + " 天没有压力记录"));
        trendChart.setData(days, avgs, cnts, selDayStart);
        trendEmoBar.removeAllViews();
        int[] colors = {0, Charts.Palette.E1, Charts.Palette.E2, Charts.Palette.E3};
        for (int code = 3; code >= 1; code--) {
            if (emoCnt[code] <= 0) continue;
            View v = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setColor(colors[code]);
            g.setCornerRadius(dp(999));
            v.setBackground(g);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, emoCnt[code]);
            if (trendEmoBar.getChildCount() > 0) lp.leftMargin = dp(2);
            trendEmoBar.addView(v, lp);
        }
        SpannableStringBuilder lg = new SpannableStringBuilder();
        lg.append(legendLine(Charts.Palette.E3, "愉悦", emoCnt[3] + " 天"));
        lg.append("    ").append(legendLine(Charts.Palette.E2, "平静", emoCnt[2] + " 天"));
        lg.append("    ").append(legendLine(Charts.Palette.E1, "不愉悦", emoCnt[1] + " 天"));
        if (none > 0) lg.append("    无记录 ").append(String.valueOf(none)).append(" 天");
        trendEmoLegend.setText(lg);
        paintTrendBtns();
    }

    private void applyStepsSection(HealthData d) {
        boolean has = d.stepsToday > 0;
        show(stepsTotal, has); show(stepBars, has); show(stepsAxis, has); show(stepsEmpty, !has);
        show(stepsGoalTxt, has); show(stepGoalBar, has);
        if (!has) {
            stepsEmpty.setText(emptySectionText(d));
            stepGoalBar.setFraction(0);
        } else {
            int best = 0, bestHour = 0;
            for (int i = 0; i < 24; i++) if (d.stepsByHour[i] > best) { best = d.stepsByHour[i]; bestHour = i; }
            int goal = BandService.stepGoal(this);
            stepsTotal.setText(stats(d.isToday ? "今天" : "这一天", String.format(Locale.ROOT, "%,d", d.stepsToday) + " 步",
                    "最多", String.format(Locale.ROOT, "%02d:00", bestHour) + "（" + String.format(Locale.ROOT, "%,d", best) + " 步）",
                    "目标", String.format(Locale.ROOT, "%,d", goal)));
            stepBars.setData(d.stepsByHour, Charts.Palette.STEP);
            stepGoalBar.setFraction(d.stepsToday / (float) goal);
            int pct = Math.round(d.stepsToday * 100f / goal);
            int diff = Math.max(0, goal - d.stepsToday);
            stepsGoalTxt.setText("目标 " + String.format(Locale.ROOT, "%,d", goal) + " 步 · " + pct + "% · "
                    + (diff > 0 ? ("还差 " + String.format(Locale.ROOT, "%,d", diff) + " 步") : "已达标"));
        }
        /* ★0.1.22 T5 近 7 天柱状 + 目标线（每天总数按天求和，跟 dayStat().steps.total 一个口径）*/
        int total = 0;
        for (int v : d.weekSteps) total += v;
        boolean anyWeek = total > 0;
        show(stepsWeekTxt, anyWeek);
        show(stepWeek, anyWeek);
        if (anyWeek) {
            String[] labels = new String[HealthData.WEEK_DAYS];
            for (int i = 0; i < HealthData.WEEK_DAYS; i++)
                labels[i] = new SimpleDateFormat("M/d", Locale.ROOT).format(new Date(d.weekDayStart[i]));
            stepsWeekTxt.setText("近 7 天 · 合计 " + String.format(Locale.ROOT, "%,d", total) + " 步");
            stepWeek.setData(d.weekSteps, labels, BandService.stepGoal(this), HealthData.WEEK_DAYS - 1);
        }
    }

    private void doSync() {
        BandService s = BandService.instance;
        if (s == null || s.session == null) { toast("先在主界面点「连接」"); return; }
        if (!s.session.isReady()) { toast("还在连，等状态变成「已连接」再点"); return; }
        s.session.syncNow();
        syncTxt.setText("同步中…");
        h.postDelayed(() -> syncTxt.setText("同步"), 2500);
        h.postDelayed(this::refresh, 1500);
        h.postDelayed(this::refresh, 6000);
    }

    /* ── helpers ───────────────────────────────────────────────────────────── */

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private TextView tv(CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setLineSpacing(0, 1.2f);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView bigValue() {
        TextView t = tv("—", 26, ink, true);
        t.setPadding(0, dp(2), 0, 0);
        return t;
    }

    private TextView pillText(String s) {
        TextView t = tv(s, 12, ink, true);
        t.setPadding(dp(11), dp(5), dp(11), dp(5));
        GradientDrawable g = new GradientDrawable();
        g.setColor(ui.t.surface2);
        g.setCornerRadius(dp(999));
        g.setStroke(dp(1), stroke);
        t.setBackground(g);
        return t;
    }

    private GradientDrawable pillBg(int fill, int border) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(999));
        g.setStroke(dp(1), border);
        return g;
    }

    private GradientDrawable rounded(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(14), dp(14), dp(14));
        c.setBackground(new Charts.PanelBg(card, stroke, 1, 18, density));
        return c;
    }

    private LinearLayout wrap(View v) {
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        w.addView(v, lp);
        return w;
    }

    private void addCardTitle(LinearLayout card, String title, String subText) {
        LinearLayout r = row();
        r.setGravity(Gravity.BOTTOM);
        r.addView(tv(title, 15, ink, true));
        TextView s = tv(subText, 12, sub, false);
        s.setPadding(dp(10), 0, 0, dp(1));
        r.addView(s);
        card.addView(r);
    }

    private TextView subLabel(String s) {
        TextView t = tv(s, 13, ink, true);
        t.setPadding(0, dp(14), 0, 0);
        return t;
    }

    private TextView emptyText() {
        TextView t = tv("", 12, sub, false);
        t.setLineSpacing(0, 1.5f);
        t.setPadding(0, dp(8), 0, 0);
        t.setVisibility(View.GONE);
        return t;
    }

    private String emptyTileText(HealthData d) { return d.anything ? (d.isToday ? "今天还没有" : "这一天没有") : "还没同步过"; }

    private String emptySectionText(HealthData d) { return d.anything ? (d.isToday ? "今天还没有记录" : "这一天没有记录") : "还没同步过 —— 点上面「立即同步」"; }

    private void show(View v, boolean visible) { if (v != null) v.setVisibility(visible ? View.VISIBLE : View.GONE); }

    private void setValue(TextView v, String num, String unit) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        int s = b.length();
        b.append(num);
        b.setSpan(new AbsoluteSizeSpan(26, true), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new StyleSpan(Typeface.BOLD), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new ForegroundColorSpan(ink), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (unit != null) {
            b.append(" ");
            s = b.length();
            b.append(unit);
            b.setSpan(new AbsoluteSizeSpan(11, true), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            b.setSpan(new ForegroundColorSpan(sub), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        v.setText(b);
    }

    private void setValue(TextView v, String n1, String u1, String n2, String u2) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        span(b, n1, 26, ink, true);
        b.append(" ");
        span(b, u1, 11, sub, false);
        b.append("  ");
        span(b, n2, 26, ink, true);
        b.append(" ");
        span(b, u2, 11, sub, false);
        v.setText(b);
    }

    /** Append {@code text} to {@code b} with size/colour/weight spans and return the same builder. */
    private SpannableStringBuilder span(SpannableStringBuilder b, String text, int sizeSp, int color, boolean bold) {
        int s = b.length();
        b.append(text);
        b.setSpan(new AbsoluteSizeSpan(sizeSp, true), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new ForegroundColorSpan(color), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (bold) b.setSpan(new StyleSpan(Typeface.BOLD), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return b;
    }

    private CharSequence stats(String... pairs) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (b.length() > 0) b.append("    ");
            int s = b.length();
            b.append(pairs[i]);
            b.setSpan(new ForegroundColorSpan(sub), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            b.append(" ");
            span(b, pairs[i + 1], 12, ink, true);
        }
        return b;
    }

    /** Legend line "■ 深睡 2 小时 10 分" (coloured square + grey label + bold value). */
    private CharSequence legendLine(int color, String label, String value) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        b.append("■ ");
        b.setSpan(new ForegroundColorSpan(color), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int s = b.length();
        b.append(label);
        b.setSpan(new ForegroundColorSpan(sub), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.append(" ");
        span(b, value, 12, ink, true);
        return b;
    }

    /** Axis row: first label left, middle centred, last right (Nexus justify-content: space-between). */
    private LinearLayout axis(String... labels) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(4), 0, 0);
        for (int i = 0; i < labels.length; i++) {
            TextView t = tv(labels[i], 10, sub, false);
            t.setAlpha(0.8f);
            int g = i == 0 ? Gravity.LEFT : i == labels.length - 1 ? Gravity.RIGHT : Gravity.CENTER;
            t.setGravity(g);
            r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        return r;
    }

    private String dateText(long nowMs) {
        String[] wk = {"日", "一", "二", "三", "四", "五", "六"};
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(nowMs);
        return (c.get(Calendar.MONTH) + 1) + "月" + c.get(Calendar.DAY_OF_MONTH) + "日 · 周" + wk[c.get(Calendar.DAY_OF_WEEK) - 1];
    }

    private static String hhmm(long ms) {
        return new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(ms));
    }

    private static String hmShort(int minutes) {
        int hh = minutes / 60, mm = minutes % 60;
        if (hh <= 0) return mm + " 分";
        return hh + " 小时" + (mm > 0 ? " " + mm + " 分" : "");
    }

    private static String[] hmParts(int minutes) {
        return new String[]{String.valueOf(minutes / 60), String.valueOf(minutes % 60)};
    }

    private static String emoText(int code) {
        return code == 3 ? "愉悦" : code == 2 ? "平静" : code == 1 ? "不愉悦" : "—";
    }

    private static int alpha(int color, float a) {
        return Color.argb(Math.max(0, Math.min(255, (int) (a * 255))), Color.red(color), Color.green(color), Color.blue(color));
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}

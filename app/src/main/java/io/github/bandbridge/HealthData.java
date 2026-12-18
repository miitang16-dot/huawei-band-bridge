package io.github.bandbridge;

import android.content.Context;
import android.content.SharedPreferences;

import io.github.bandbridge.core.BandSession;
import io.github.bandbridge.core.data.DictStore;
import io.github.bandbridge.core.data.DictSync;
import io.github.bandbridge.core.data.SampleStore;
import io.github.bandbridge.core.data.StressSync;
import io.github.bandbridge.core.data.TruSleepStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Everything the health page shows, read from the local stores on a worker thread.
 *
 * <p>Same data the MCP tools read: minute samples (heart rate / SpO2 / steps / resting HR),
 * TruSleep nights, stress records and emotion records. Nothing is fetched from the band here and
 * nothing is invented: a missing reading stays missing (empty array / 0), and every value carries
 * the time it was recorded.</p>
 *
 * <p>★0.1.22（她 2026-12-18 工作清单 T1–T6）：健康页能翻看最近 10 天（跟 Nexus 手环记录一样），
 * 所以 load() 多带一个「哪一天」参数；今天的行为跟以前完全一样（缺数据时回退到最近 36 小时），
 * 过去的日期只看那一天自己的记录，不拿别天的数来顶。还顺带算了：
 * 近 7 天步数 / 最近 7 晚睡眠 / 最近 30 天日均压力与情绪日归类 / 生日 → 最大心率 → 五档心率区间。
 * 口径跟 Nexus bandStat / bandData 一致：心率只算 > 0 的格，0 = 那一分钟没测；步数是逐分钟增量求和。</p>
 *
 * <p>Works with or without a running session: when the service is off the stores are opened
 * directly from the app's private directory, so past data is still visible.</p>
 */
final class HealthData {

    static final int TREND_DAYS = 30;
    static final int WEEK_DAYS = 7;
    static final long DAY_MS = 86_400_000L;

    /* 心率区间五档（照华为运动健康；边界按最大心率的比例，SAME as Nexus bandStat.HR_ZONE_TABLE）*/
    static final String[] ZONE_NAMES = { "静息", "燃脂", "有氧", "无氧", "极限" };
    static final float[] ZONE_LO = { 0f, 0.5f, 0.6f, 0.7f, 0.8f };
    static final float[] ZONE_HI = { 0.5f, 0.6f, 0.7f, 0.8f, 1f };
    static final int[] ZONE_COLORS = { 0xFFA9C8EA, 0xFF8FC9A8, 0xFFF0C46A, 0xFFE98A7A, 0xFFD66A8A };

    long nowMs, dayStartMs, dayEndMs, queryToMs, todayStartMs;
    boolean isToday;
    long lastDataMs;                     // newest minute sample in the selected day (0 = none)

    /* connection */
    boolean serviceRunning;
    boolean connected;
    String model = "";
    int battery = -1;
    boolean calibrated;

    /* heart rate (selected day) */
    boolean hasHr;
    int hr, restingHr;
    long hrAtMs;
    int hrMin, hrMax, hrAvg, hrCount;
    long[] hrT = new long[0];
    int[] hrV = new int[0];
    int[] hrSpark = new int[0];          // 96 bins of 15 minutes over the day

    /* SpO2 (selected day) */
    boolean hasSpo;
    int spo;
    long spoAtMs;
    int spoMin, spoMax, spoAvg, spoCount;
    long[] spoT = new long[0];
    int[] spoV = new int[0];

    /* steps (selected day) */
    int stepsToday;
    long stepsAtMs;
    int[] stepsByHour = new int[24];
    long[] weekDayStart = new long[WEEK_DAYS];
    int[] weekSteps = new int[WEEK_DAYS];

    /* sleep of the selected day */
    boolean hasSleep;
    long sleepFallMs, sleepWakeMs;
    int sleepScore, sleepTotalMin, sleepDeepMin, sleepLightMin, sleepRemMin, sleepAwakeMin;
    int sleepAvgHr, sleepMinSpo, sleepAvgBreath;
    long[] sleepRunStart = new long[0];
    int[] sleepRunMin = new int[0];
    int[] sleepRunCode = new int[0];
    /* 睡那一觉覆盖的每分钟心率（真实分钟档；没有就空着，浮标只显示阶段，不编数）*/
    long[] sleepHrT = new long[0];
    int[] sleepHrV = new int[0];
    /* naps that woke up the same day as the night above (already counted in sleepTotalMin) */
    int sleepNapMin;
    String sleepNapText = "";

    /** One row of the 7-night comparison (missing nights keep ok=false and are shown as no record). */
    static final class NightBrief {
        boolean ok;
        long fall, wake;
        int totalMin, score, deepPct;
        int deepMin, lightMin, remMin, awakeMin;
    }
    NightBrief[] weekNights = new NightBrief[WEEK_DAYS];

    /* stress (selected day) */
    boolean hasStress;
    int stressScore, stressLevel;
    long stressAtMs;
    long[] stressT = new long[0];
    int[] stressV = new int[0];
    int stressAvg, stressMax, stressCount;
    int[] stressDist = new int[5];

    /* emotion (selected day) */
    boolean hasEmotion;
    int emoCode, emoValence = -1, emoArousal = -1;
    long emoAtMs;
    long[] emoStart = new long[0];
    long[] emoEnd = new long[0];
    int[] emoCodeArr = new int[0];
    int[] emoCnt = new int[4];

    /* ★0.1.22 最近 30 天趋势（按本地自然日，最后一个 = 今天；0 = 那天没有记录）*/
    long trendStartMs;
    int[] trendStressAvg = new int[TREND_DAYS];
    int[] trendStressN = new int[TREND_DAYS];
    int[] trendEmoCode = new int[TREND_DAYS];   // 0 none / 1 不愉悦 / 2 平静 / 3 愉悦

    /* ★0.1.22 个人资料生日 → 年龄 → HRmax；心率区间分钟数 + 各小时分布 */
    int profileAge;
    int hrMaxHr;
    int[] hrZoneMin = new int[5];
    int[][] hrZoneHourMin = new int[5][24];
    int hrZoneTotal;

    boolean anything;

    private HealthData() { }

    /** Today (kept for callers that just want today's line, e.g. MainActivity). */
    static HealthData load(Context ctx, BandSession session) {
        return load(ctx, session, dayStart(System.currentTimeMillis()));
    }

    /** Load one selected day (dayStartMs = local 0:00 of that day). */
    static HealthData load(Context ctx, BandSession session, long selectedDayStartMs) {
        HealthData d = new HealthData();
        d.nowMs = System.currentTimeMillis();
        d.todayStartMs = dayStart(d.nowMs);
        d.dayStartMs = selectedDayStartMs > 0 ? selectedDayStartMs : d.todayStartMs;
        d.isToday = d.dayStartMs == d.todayStartMs;
        d.dayEndMs = d.dayStartMs + DAY_MS;
        d.queryToMs = d.isToday ? d.nowMs : d.dayEndMs - 1;
        d.serviceRunning = session != null;
        d.connected = session != null && session.isReady();
        if (session != null) {
            d.model = session.model() == null ? "" : session.model();
            d.battery = session.battery();
            d.calibrated = session.calibration() != null;
        } else {
            d.calibrated = StressSync.loadCalib(ctx) != null;
        }

        /* ★0.1.22 生日从本机资料里读（主界面「个人资料」存的）；没填 → age=0 → 不猜心率区间 */
        try {
            SharedPreferences sp = ctx.getSharedPreferences(BandService.SP, Context.MODE_PRIVATE);
            d.profileAge = ageFromBirthday(sp.getString("birthday", ""), d.nowMs);
            d.hrMaxHr = d.profileAge > 0 ? 220 - d.profileAge : 0;
        } catch (Throwable ignored) { }

        SampleStore samples = session != null ? session.samples() : new SampleStore(ctx);
        TruSleepStore sleeps = session != null ? session.truSleep() : new TruSleepStore(ctx);
        DictStore stress = session != null ? session.stress() : new DictStore(ctx, "stress");
        DictStore emotion = session != null ? session.emotion() : new DictStore(ctx, DictSync.EMOTION);

        readSamples(d, samples);
        readZones(d);
        readWeekSteps(d, samples);
        readSleep(d, sleeps, samples);
        readWeekNights(d, sleeps);
        readStress(d, stress);
        readEmotion(d, emotion);
        readTrend(d, stress, emotion);
        d.anything = d.hasHr || d.hasSpo || d.stepsToday > 0 || d.hasSleep || d.hasStress || d.hasEmotion;
        return d;
    }

    /* ── minute samples ─────────────────────────────────────────────────── */

    private static void readSamples(HealthData d, SampleStore store) {
        JSONObject q = store.query(d.dayStartMs / 1000L, d.queryToMs / 1000L);
        JSONObject today = q;
        JSONArray t = today.optJSONArray("t"), hr = today.optJSONArray("hr"), spo = today.optJSONArray("spo"),
                st = today.optJSONArray("steps"), rhr = today.optJSONArray("rhr");
        if (t == null) t = new JSONArray();
        if (hr == null) hr = new JSONArray();
        if (spo == null) spo = new JSONArray();
        if (st == null) st = new JSONArray();
        if (rhr == null) rhr = new JSONArray();

        int minHr = Integer.MAX_VALUE, maxHr = 0, sumHr = 0, nHr = 0;
        int minSpo = 999, maxSpo = 0, sumSpo = 0, nSpo = 0;
        int steps = 0, rest = 0;
        long stepsAt = 0;
        long lastHrT = 0, lastSpoT = 0;
        int lastHrV = 0, lastSpoV = 0;
        List<Long> seriesT = new ArrayList<>();
        List<Integer> seriesV = new ArrayList<>();
        List<Long> spoT = new ArrayList<>();
        List<Integer> spoV = new ArrayList<>();
        int[] bins = new int[96];
        int[] binN = new int[96];
        for (int i = 0; i < t.length(); i++) {
            long tm = t.optLong(i);
            int h = hr.optInt(i), sp = spo.optInt(i), s = st.optInt(i), r = rhr.optInt(i);
            if (h > 0) {
                minHr = Math.min(minHr, h); maxHr = Math.max(maxHr, h); sumHr += h; nHr++;
                seriesT.add(tm); seriesV.add(h);
                lastHrT = tm; lastHrV = h;
                int bin = (int) Math.min(95, Math.max(0, (tm - d.dayStartMs) / 900_000L));
                bins[bin] += h; binN[bin]++;
            }
            if (sp > 0) {
                minSpo = Math.min(minSpo, sp); maxSpo = Math.max(maxSpo, sp); sumSpo += sp; nSpo++;
                spoT.add(tm); spoV.add(sp);
                lastSpoT = tm; lastSpoV = sp;
            }
            if (s > 0) { steps += s; stepsAt = tm; }
            if (r > 0) rest = r;
        }
        d.lastDataMs = d.isToday ? store.lastTs() * 1000L : (t.length() == 0 ? 0 : t.optLong(t.length() - 1));
        if (nHr > 0) {
            d.hrMin = minHr; d.hrMax = maxHr; d.hrAvg = Math.round(sumHr / (float) nHr); d.hrCount = nHr;
            d.hasHr = true;
            d.restingHr = rest;
            d.hrT = new long[seriesT.size()];
            d.hrV = new int[seriesV.size()];
            for (int i = 0; i < seriesT.size(); i++) { d.hrT[i] = seriesT.get(i); d.hrV[i] = seriesV.get(i); }
            d.hrSpark = new int[96];
            for (int i = 0; i < 96; i++) d.hrSpark[i] = binN[i] == 0 ? 0 : Math.round(bins[i] / (float) binN[i]);
            if (!d.isToday) { d.hr = lastHrV; d.hrAtMs = lastHrT; }
        }
        if (nSpo > 0) {
            d.hasSpo = true; d.spoMin = minSpo; d.spoMax = maxSpo; d.spoAvg = Math.round(sumSpo / (float) nSpo); d.spoCount = nSpo;
            d.spoT = new long[spoT.size()];
            d.spoV = new int[spoV.size()];
            for (int i = 0; i < spoT.size(); i++) { d.spoT[i] = spoT.get(i); d.spoV[i] = spoV.get(i); }
            if (!d.isToday) { d.spo = lastSpoV; d.spoAtMs = lastSpoT; }
        }
        d.stepsToday = steps;
        d.stepsAtMs = stepsAt;
        for (int i = 0; i < t.length(); i++) {
            int s = st.optInt(i);
            if (s <= 0) continue;
            int hour = hourOf(t.optLong(i));
            d.stepsByHour[hour] += s;
        }

        /* newest readings for today, allowed to be from yesterday evening (a page opened at 00:10
           should still show the last reading instead of "no data"). Past days only use their own day. */
        if (d.isToday) {
            JSONObject recent = store.query((d.nowMs - 36 * 3600_000L) / 1000L, d.nowMs / 1000L);
            JSONArray rt = recent.optJSONArray("t"), rhrArr = recent.optJSONArray("hr"), rspo = recent.optJSONArray("spo");
            if (rt != null && rhrArr != null) {
                for (int i = rt.length() - 1; i >= 0; i--) {
                    int h = rhrArr.optInt(i);
                    if (h > 0) { d.hr = h; d.hrAtMs = rt.optLong(i); break; }
                }
            }
            if (rt != null && rspo != null) {
                for (int i = rt.length() - 1; i >= 0; i--) {
                    int v = rspo.optInt(i);
                    if (v > 0) { d.spo = v; d.spoAtMs = rt.optLong(i); break; }
                }
            }
        }
        d.hasSpo = d.hasSpo || d.spo > 0;
        d.hasHr = d.hasHr || d.hr > 0;
    }

    /* ── heart-rate zones (T4) ──────────────────────────────────────────── */

    static int zoneOf(int v, int hrmax) {
        if (v <= 0 || hrmax <= 0) return -1;
        float r = v / (float) hrmax;
        for (int i = 0; i < ZONE_LO.length; i++) if (r >= ZONE_LO[i] && r < ZONE_HI[i]) return i;
        return ZONE_LO.length - 1;
    }

    private static void readZones(HealthData d) {
        if (d.hrMaxHr <= 0) return;
        for (int i = 0; i < d.hrT.length; i++) {
            int z = zoneOf(d.hrV[i], d.hrMaxHr);
            if (z < 0) continue;
            d.hrZoneMin[z]++;
            d.hrZoneTotal++;
            if (d.hrT[i] >= d.dayStartMs && d.hrT[i] < d.dayEndMs)
                d.hrZoneHourMin[z][hourOf(d.hrT[i])]++;
        }
    }

    /** 整岁（生日 YYYY-MM-DD）；没填 / 格式不对 / 未来日期 ⇒ 0 */
    static int ageFromBirthday(String bd, long nowMs) {
        if (bd == null) return 0;
        bd = bd.trim();
        if (!bd.matches("\\d{4}-\\d{2}-\\d{2}")) return 0;
        try {
            String[] p = bd.split("-");
            int y = Integer.parseInt(p[0]), mo = Integer.parseInt(p[1]) - 1, dd = Integer.parseInt(p[2]);
            java.util.Calendar now = java.util.Calendar.getInstance();
            now.setTimeInMillis(nowMs);
            int age = now.get(java.util.Calendar.YEAR) - y;
            if (age < 0) return 0;
            int md = (now.get(java.util.Calendar.MONTH) - mo);
            if (md == 0) md = now.get(java.util.Calendar.DAY_OF_MONTH) - dd;
            if (md < 0) age--;
            return (age > 0 && age < 130) ? age : 0;
        } catch (Throwable t) { return 0; }
    }

    /* ── last 7 days of steps (T5) ──────────────────────────────────────── */

    private static void readWeekSteps(HealthData d, SampleStore store) {
        for (int i = 0; i < WEEK_DAYS; i++) {
            long ds = d.dayStartMs - (WEEK_DAYS - 1 - i) * DAY_MS;
            long de = ds + DAY_MS - 1;
            d.weekDayStart[i] = ds;
            JSONObject q = store.query(ds / 1000L, de / 1000L);
            JSONArray st = q.optJSONArray("steps");
            int sum = 0;
            if (st != null) for (int j = 0; j < st.length(); j++) sum += st.optInt(j);
            d.weekSteps[i] = sum;
        }
    }

    /* ── TruSleep ───────────────────────────────────────────────────────── */

    private static void readSleep(HealthData d, TruSleepStore store, SampleStore samples) {
        /* Selected day's sleep = the longest record that woke up that day (the night) + the others (naps).
           Taking "the record that woke up last" let a 10:00 nap replace the whole night.
           For today only, if the day has nothing yet, fall back to the newest night (same as before). */
        JSONObject q = store.query(d.dayStartMs - 18 * 3600_000L, d.dayEndMs - 1);
        SleepDay day = SleepDay.of(q.optJSONArray("nights"), d.dayStartMs, d.dayEndMs);
        JSONObject night;
        if (day != null) night = day.main;
        else if (d.isToday) {
            night = lastNight(store, d.nowMs - 36 * 3600_000L);
            if (night == null) night = lastNight(store, d.nowMs - 7 * DAY_MS);
        } else night = null;
        if (night == null) return;
        long fall = night.optLong("fall"), wake = night.optLong("wake");
        if (fall <= 0 || wake <= fall) return;
        JSONObject by = night.optJSONObject("byCode");
        int light = by == null ? 0 : by.optInt("1"), rem = by == null ? 0 : by.optInt("2"),
                deep = by == null ? 0 : by.optInt("3"), awake = by == null ? 0 : by.optInt("4");
        int total = SleepDay.minutes(night);
        d.sleepNapMin = 0;
        d.sleepNapText = "";
        if (day != null && day.napMin > 0) {
            d.sleepNapMin = day.napMin;
            StringBuilder sb = new StringBuilder();
            for (JSONObject n : day.naps) {
                if (sb.length() > 0) sb.append("、");
                sb.append(SleepDay.hhmm(n.optLong("fall"))).append("→").append(SleepDay.hhmm(n.optLong("wake")));
            }
            d.sleepNapText = sb.toString();
            total += day.napMin;
        }
        d.hasSleep = true;
        d.sleepFallMs = fall; d.sleepWakeMs = wake;
        d.sleepScore = night.optInt("score");
        d.sleepTotalMin = total;
        d.sleepDeepMin = deep; d.sleepLightMin = light; d.sleepRemMin = rem; d.sleepAwakeMin = awake;
        d.sleepAvgHr = night.optInt("avgHr");
        d.sleepMinSpo = night.optInt("minSpo");
        d.sleepAvgBreath = night.optInt("avgBreath");
        JSONArray runs = night.optJSONArray("runs");
        if (runs != null && runs.length() > 0) {
            d.sleepRunStart = new long[runs.length()];
            d.sleepRunMin = new int[runs.length()];
            d.sleepRunCode = new int[runs.length()];
            for (int i = 0; i < runs.length(); i++) {
                JSONArray r = runs.optJSONArray(i);
                if (r == null || r.length() < 3) { d.sleepRunMin[i] = 0; continue; }
                d.sleepRunStart[i] = r.optLong(0);
                d.sleepRunMin[i] = r.optInt(1);
                d.sleepRunCode[i] = r.optInt(2);
            }
        }
        /* per-minute HR covering that night (real samples only; missing minutes stay absent) */
        try {
            JSONObject hq = samples.query((fall - 60_000L) / 1000L, (wake + 60_000L) / 1000L);
            JSONArray ht = hq.optJSONArray("t"), hv = hq.optJSONArray("hr");
            List<Long> ts = new ArrayList<>();
            List<Integer> vs = new ArrayList<>();
            if (ht != null && hv != null) {
                for (int i = 0; i < Math.min(ht.length(), hv.length()); i++) {
                    int v = hv.optInt(i);
                    if (v > 0) { ts.add(ht.optLong(i)); vs.add(v); }
                }
            }
            d.sleepHrT = new long[ts.size()];
            d.sleepHrV = new int[vs.size()];
            for (int i = 0; i < ts.size(); i++) { d.sleepHrT[i] = ts.get(i); d.sleepHrV[i] = vs.get(i); }
        } catch (Throwable ignored) { }
    }

    private static void readWeekNights(HealthData d, TruSleepStore store) {
        JSONObject q = store.query(d.dayStartMs - 7 * DAY_MS - 18 * 3600_000L, d.dayEndMs - 1);
        JSONArray nights = q.optJSONArray("nights");
        for (int i = 0; i < WEEK_DAYS; i++) {
            d.weekNights[i] = new NightBrief();
            long ds = d.dayStartMs - (WEEK_DAYS - 1 - i) * DAY_MS;
            SleepDay sd = SleepDay.of(nights, ds, ds + DAY_MS);
            if (sd == null || sd.main == null) continue;
            JSONObject n = sd.main;
            long fall = n.optLong("fall"), wake = n.optLong("wake");
            if (fall <= 0 || wake <= fall) continue;
            NightBrief b = d.weekNights[i];
            b.ok = true; b.fall = fall; b.wake = wake;
            b.totalMin = sd.mainMin;
            b.score = n.optInt("score");
            JSONObject by = n.optJSONObject("byCode");
            b.deepMin = by == null ? 0 : by.optInt("3");
            b.lightMin = by == null ? 0 : by.optInt("1");
            b.remMin = by == null ? 0 : by.optInt("2");
            b.awakeMin = by == null ? 0 : by.optInt("4");
            int sleepSum = b.deepMin + b.lightMin + b.remMin;
            b.deepPct = sleepSum > 0 ? Math.round(b.deepMin * 100f / sleepSum) : 0;
        }
    }

    private static JSONObject lastNight(TruSleepStore store, long fromMs) {
        JSONArray nights = store.query(fromMs, System.currentTimeMillis()).optJSONArray("nights");
        if (nights == null) return null;
        JSONObject best = null;
        long bestWake = 0;
        for (int i = 0; i < nights.length(); i++) {
            JSONObject n = nights.optJSONObject(i);
            if (n == null) continue;
            long w = n.optLong("wake");
            if (w > bestWake) { bestWake = w; best = n; }
        }
        return best;
    }

    /* ── stress ─────────────────────────────────────────────────────────── */

    private static void readStress(HealthData d, DictStore store) {
        long sum = 0;
        int n = 0, max = 0;
        List<long[]> pts = new ArrayList<>();   // {t, v}
        JSONArray recs = store.query(d.dayStartMs, d.queryToMs).optJSONArray("recs");
        if (recs != null) {
            for (int i = 0; i < recs.length(); i++) {
                JSONObject r = recs.optJSONObject(i);
                if (r == null) continue;
                JSONObject rv = r.optJSONObject("v");
                int v = rv == null ? 0 : rv.optInt("score");
                if (v <= 0) continue;
                long tm = r.optLong("end", r.optLong("start"));
                pts.add(new long[]{tm, v});
                sum += v; n++; max = Math.max(max, v);
                int lv = Charts.Palette.stressLevel(v);
                if (lv >= 1 && lv <= 4) d.stressDist[lv]++;
            }
        }
        pts.sort((a, b) -> Long.compare(a[0], b[0]));
        d.hasStress = n > 0;
        d.stressCount = n;
        d.stressAvg = n == 0 ? 0 : Math.round(sum / (float) n);
        d.stressMax = max;
        d.stressT = new long[pts.size()];
        d.stressV = new int[pts.size()];
        for (int i = 0; i < pts.size(); i++) { d.stressT[i] = pts.get(i)[0]; d.stressV[i] = (int) pts.get(i)[1]; }
        if (n > 0) {
            d.stressScore = d.stressV[n - 1];
            d.stressAtMs = d.stressT[n - 1];
            d.stressLevel = Charts.Palette.stressLevel(d.stressScore);
        }
        /* a page opened before the band measured today: show the newest record, with its real time */
        if (!d.hasStress && d.isToday) {
            JSONObject o = newest(store.query(d.nowMs - 36 * 3600_000L, d.nowMs));
            JSONObject ov = o == null ? null : o.optJSONObject("v");
            int v = ov == null ? 0 : ov.optInt("score");
            if (v > 0) {
                d.hasStress = true;
                d.stressScore = v;
                d.stressLevel = Charts.Palette.stressLevel(v);
                d.stressAtMs = o.optLong("end", o.optLong("start"));
            }
        }
    }

    private static JSONObject newest(JSONObject query) {
        JSONArray recs = query == null ? null : query.optJSONArray("recs");
        if (recs == null || recs.length() == 0) return null;
        JSONObject best = null;
        long bestT = 0;
        for (int i = 0; i < recs.length(); i++) {
            JSONObject r = recs.optJSONObject(i);
            if (r == null) continue;
            long tm = Math.max(r.optLong("start"), Math.max(r.optLong("end"), r.optLong("mod")));
            if (tm >= bestT) { bestT = tm; best = r; }
        }
        return best;
    }

    /* ── emotion ────────────────────────────────────────────────────────── */

    private static void readEmotion(HealthData d, DictStore store) {
        List<long[]> rows = new ArrayList<>();   // {start, end, code}
        JSONArray recs = store.query(d.dayStartMs, d.queryToMs).optJSONArray("recs");
        if (recs != null) {
            for (int i = 0; i < recs.length(); i++) {
                JSONObject r = recs.optJSONObject(i);
                if (r == null) continue;
                JSONObject v = r.optJSONObject("v");
                if (v == null) continue;
                int code = (int) Math.round(v.optDouble("500031195"));
                long s = r.optLong("start"), e = r.optLong("end");
                rows.add(new long[]{s, e > s ? e : s + 5 * 60_000L, code});
                if (code >= 1 && code <= 3) d.emoCnt[code]++;
            }
        }
        rows.sort((a, b) -> Long.compare(a[0], b[0]));
        d.hasEmotion = !rows.isEmpty();
        d.emoStart = new long[rows.size()];
        d.emoEnd = new long[rows.size()];
        d.emoCodeArr = new int[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            d.emoStart[i] = rows.get(i)[0];
            d.emoEnd[i] = rows.get(i)[1];
            d.emoCodeArr[i] = (int) rows.get(i)[2];
        }
        JSONObject last = null;
        if (d.hasEmotion) last = recAt(store, d.emoStart[d.emoStart.length - 1]);
        if (last == null && d.isToday) last = newestEmotion(store, d.nowMs - 36 * 3600_000L);
        JSONObject lv = last == null ? null : last.optJSONObject("v");
        if (lv != null) {
            d.emoCode = (int) Math.round(lv.optDouble("500031195"));
            if (lv.has("500031347")) d.emoValence = (int) Math.round(lv.optDouble("500031347"));
            if (lv.has("500031842")) d.emoArousal = (int) Math.round(lv.optDouble("500031842"));
            d.emoAtMs = last.optLong("start");
            d.hasEmotion = d.hasEmotion || d.emoCode > 0;
        }
    }

    private static JSONObject recAt(DictStore store, long startMs) {
        JSONArray recs = store.query(startMs, startMs).optJSONArray("recs");
        return recs == null || recs.length() == 0 ? null : recs.optJSONObject(0);
    }

    private static JSONObject newestEmotion(DictStore store, long fromMs) {
        JSONObject q = store.query(fromMs, System.currentTimeMillis());
        JSONArray recs = q.optJSONArray("recs");
        if (recs == null) return null;
        JSONObject best = null;
        long bestT = 0;
        for (int i = 0; i < recs.length(); i++) {
            JSONObject r = recs.optJSONObject(i);
            if (r == null) continue;
            long tm = r.optLong("start");
            if (tm >= bestT) { bestT = tm; best = r; }
        }
        return best;
    }

    /* ── 30-day trend (T6): daily average stress + one emotion bucket per day ── */

    private static void readTrend(HealthData d, DictStore stress, DictStore emotion) {
        d.trendStartMs = d.todayStartMs - (TREND_DAYS - 1) * DAY_MS;
        long[] sSum = new long[TREND_DAYS];
        int[] sN = new int[TREND_DAYS];
        JSONArray srecs = stress.query(d.trendStartMs, d.nowMs).optJSONArray("recs");
        if (srecs != null) {
            for (int i = 0; i < srecs.length(); i++) {
                JSONObject r = srecs.optJSONObject(i);
                if (r == null) continue;
                JSONObject rv = r.optJSONObject("v");
                int v = rv == null ? 0 : rv.optInt("score");
                if (v <= 0) continue;
                long tm = r.optLong("end", r.optLong("start"));
                int idx = (int) Math.round((dayStart(tm) - d.trendStartMs) / (double) DAY_MS);
                if (idx < 0 || idx >= TREND_DAYS) continue;
                sSum[idx] += v; sN[idx]++;
            }
        }
        for (int i = 0; i < TREND_DAYS; i++) {
            d.trendStressN[i] = sN[i];
            d.trendStressAvg[i] = sN[i] > 0 ? Math.round(sSum[i] / (float) sN[i]) : 0;
        }

        int[][] cnt = new int[TREND_DAYS][4];
        long[] lastT = new long[TREND_DAYS];
        int[] lastCode = new int[TREND_DAYS];
        JSONArray erecs = emotion.query(d.trendStartMs, d.nowMs).optJSONArray("recs");
        if (erecs != null) {
            for (int i = 0; i < erecs.length(); i++) {
                JSONObject r = erecs.optJSONObject(i);
                if (r == null) continue;
                JSONObject v = r.optJSONObject("v");
                if (v == null) continue;
                int code = (int) Math.round(v.optDouble("500031195"));
                if (code < 1 || code > 3) continue;
                long tm = r.optLong("start");
                int idx = (int) Math.round((dayStart(tm) - d.trendStartMs) / (double) DAY_MS);
                if (idx < 0 || idx >= TREND_DAYS) continue;
                cnt[idx][code]++;
                if (tm >= lastT[idx]) { lastT[idx] = tm; lastCode[idx] = code; }
            }
        }
        for (int i = 0; i < TREND_DAYS; i++) {
            int total = cnt[i][1] + cnt[i][2] + cnt[i][3];
            if (total == 0) { d.trendEmoCode[i] = 0; continue; }
            int mx = Math.max(cnt[i][1], Math.max(cnt[i][2], cnt[i][3]));
            int code = cnt[i][lastCode[i]] == mx ? lastCode[i] : (cnt[i][3] == mx ? 3 : cnt[i][2] == mx ? 2 : 1);
            d.trendEmoCode[i] = code;
        }
    }

    /* ── helpers ────────────────────────────────────────────────────────── */

    static long dayStart(long ms) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ms);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static int hourOf(long ms) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c.get(java.util.Calendar.HOUR_OF_DAY);
    }
}

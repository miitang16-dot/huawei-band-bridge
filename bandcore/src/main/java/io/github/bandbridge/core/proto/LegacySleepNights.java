package io.github.bandbridge.core.proto;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 老款手环（比如 Band 7）的睡眠：把基础睡眠段（0x07/0x0D，每段 = 类型 + 开始 + 分钟数）拼成「一晚一晚」，
 * 输出跟 {@code TruSleepSync} 一样形状的 JSON，这样健康页和 MCP 的 {@code band_sleep} 不用改就能显示。
 *
 * <ul>
 *   <li>段类型（GB HuaweiSampleProvider.RawTypes）：0x07 深睡 ⇒ 码 3；0x06 浅睡 ⇒ 码 1。
 *       其它类型（真机见过 1、8）<b>不是睡眠</b>（8 看着是「清醒」，见 {@link #AWAKE}）：0x07/0x0D 是「状态帧」，GB 对它们一律归为 UNKNOWN ⇒ 丢掉，见 {@link #isSleep}。
 *       （0.1.13~0.1.25 把它们当浅睡，Band 6 上几分钟的零碎状态被显示成好几觉。）</li>
 *   <li>相邻两段空档 ≤ {@link #MAX_GAP_SEC} 算同一觉，空档记成清醒（码 4）；更长就是另一觉（小睡由 SleepDay 区分）。</li>
 *   <li>老款手环没有快速眼动 / 睡眠分 / 睡眠心率这些，字段填 0；{@code src = "basic"} 标明来源。</li>
 * </ul>
 * 纯逻辑，不碰 Android，离线自测见 LegacySleepNightsSelfTest。
 */
public final class LegacySleepNights {

    /** 两段之间空多久还算同一觉（秒） */
    public static final long MAX_GAP_SEC = 60L * 60L;

    /** 一段：开始 / 结束（秒）+ 手环原始类型 */
    public static final class Seg {
        public final long start, end;
        public final int type;
        public Seg(long start, long end, int type) { this.start = start; this.end = end; this.type = type; }
    }

    private LegacySleepNights() {}

    /**
     * 清醒。2026-12-24 Band 6（Fara-B19）：用户说 7:50 醒过、手环上显示清醒，日志里 7:38 → 8:09 之间
     * 正好多出一段 3 分钟的类型 8，睡眠分钟数也停在 7:47。GB 没写这个类型，只有这一个样本。
     * 拼一晚时不用单独处理（两段睡眠之间的空档本来就记清醒），只是不能被 sleep_state 补成浅睡。
     */
    public static final int AWAKE = 0x08;

    /** 这一段是不是睡眠：只认 0x06 浅睡 / 0x07 深睡 */
    public static boolean isSleep(int rawType) { return rawType == 0x06 || rawType == 0x07; }

    /**
     * sleep_state.bin（科学睡眠开着时，手环自己判出来的「哪段在睡」）⇒ 浅睡段。
     * 小端，每条 16 字节：开始秒(4) + 结束秒(4) + 含义未知(8)。只有起止时间，没有深浅
     * （深睡 / REM 是手机端用原始数据算的，GB 也没破解），所以整段记浅睡，跟 GB 一样。
     */
    public static List<Seg> parseSleepState(byte[] data) {
        List<Seg> out = new ArrayList<>();
        if (data == null) return out;
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int p = 0; p + 16 <= data.length; p += 16) {
            long s = b.getInt(p) & 0xFFFFFFFFL, e = b.getInt(p + 4) & 0xFFFFFFFFL;
            if (s > 0 && e > s && e - s <= 24 * 3600L) out.add(new Seg(s, e, 0x06));
        }
        return out;
    }

    /**
     * 基础睡眠 + sleep_state。一段 sleep_state 里基础睡眠占了一半以上 ⇒ 信基础睡眠（它分得出深浅，空档是清醒）；
     * 占得少 ⇒ 基础睡眠没记全，把没盖住的部分按浅睡补上（不能因为碰到一小段就把整晚丢掉）。
     */
    public static List<Seg> combine(List<Seg> basic, List<Seg> state) {
        List<Seg> real = new ArrayList<>();
        for (Seg s : basic) if (isSleep(s.type) && s.end > s.start) real.add(s);
        Collections.sort(real, (a, b) -> Long.compare(a.start, b.start));
        List<Seg> out = new ArrayList<>(real);
        for (Seg s : basic) if (s.type == AWAKE && s.end > s.start) real.add(s);
        Collections.sort(real, (a, b) -> Long.compare(a.start, b.start));
        for (Seg s : state) {
            List<Seg> gaps = new ArrayList<>();
            long at = s.start, free = 0;
            for (Seg r : real) {
                if (r.end <= at || r.start >= s.end) continue;
                if (r.start > at) { gaps.add(new Seg(at, r.start, s.type)); free += r.start - at; }
                at = r.end;
            }
            if (at < s.end) { gaps.add(new Seg(at, s.end, s.type)); free += s.end - at; }
            if (free * 2 > s.end - s.start) out.addAll(gaps);
        }
        return out;
    }

    /**
     * 存一条基础睡眠前，跟已存的比：时间重叠的两条是同一觉（每次同步的起点不同，可能只拉到后半夜）。
     * 新的不到旧的八成长 ⇒ 留旧的（true）；否则新的顶掉旧的。科学睡眠（没有 src）不走这里。
     */
    public static boolean keepOld(JSONObject old, JSONObject now) {
        return (now.optLong("wake", 0) - now.optLong("fall", 0)) * 10 < (old.optLong("wake", 0) - old.optLong("fall", 0)) * 8;
    }

    /** 两条都是基础睡眠，而且时间重叠 */
    public static boolean sameSleep(JSONObject a, JSONObject b) {
        return "basic".equals(a.optString("src")) && "basic".equals(b.optString("src"))
                && a.optLong("fall", 0) < b.optLong("wake", 0) && b.optLong("fall", 0) < a.optLong("wake", 0);
    }

    /** 0.1.25 及更早存下的基础睡眠，又没有深睡 ⇒ 可能是把别的状态当成了浅睡，不可信（深睡只会来自真的 0x07） */
    public static boolean isStale(JSONObject night) {
        if (night == null || !"basic".equals(night.optString("src")) || night.optInt("v", 0) >= 2) return false;
        JSONObject by = night.optJSONObject("byCode");
        return by == null || by.optInt("3", 0) <= 0;
    }

    /** 手环原始类型 → 健康页用的阶段码（1 浅 / 2 REM / 3 深 / 4 醒） */
    public static int codeOf(int rawType) { return rawType == 0x07 ? 3 : 1; }

    public static List<JSONObject> build(List<Seg> in) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        if (in == null || in.isEmpty()) return out;
        List<Seg> segs = new ArrayList<>();
        for (Seg s : in) if (s != null && isSleep(s.type) && s.start > 0 && s.end > s.start) segs.add(s);
        Collections.sort(segs, (a, b) -> Long.compare(a.start, b.start));

        List<Seg> night = new ArrayList<>();
        long nightEnd = 0;
        for (Seg s : segs) {
            if (!night.isEmpty() && s.start - nightEnd > MAX_GAP_SEC) { out.add(nightJson(night)); night.clear(); }
            night.add(s);
            nightEnd = night.size() == 1 ? s.end : Math.max(nightEnd, s.end);
        }
        if (!night.isEmpty()) out.add(nightJson(night));
        return out;
    }

    private static JSONObject nightJson(List<Seg> night) throws Exception {
        long fall = night.get(0).start, wake = fall;
        for (Seg s : night) wake = Math.max(wake, s.end);

        // 一分钟一格铺出来：先全标清醒，再按段覆盖（重叠时深睡优先）
        int n = (int) ((wake - fall + 59) / 60);
        int[] min = new int[n];
        for (int i = 0; i < n; i++) min[i] = 4;
        for (Seg s : night) {
            int code = codeOf(s.type);
            int a = (int) ((s.start - fall) / 60), b = (int) Math.min(n, (s.end - fall + 59) / 60);
            for (int i = Math.max(0, a); i < b; i++) if (min[i] == 4 || code == 3) min[i] = code;
        }

        JSONArray runs = new JSONArray();
        Map<Integer, Integer> byCode = new TreeMap<>();
        int rc = min[0], rn = 0;
        long rs = fall;
        for (int i = 0; i < n; i++) {
            byCode.put(min[i], (byCode.containsKey(min[i]) ? byCode.get(min[i]) : 0) + 1);
            if (min[i] == rc) { rn++; continue; }
            runs.put(new JSONArray().put(rs * 1000L).put(rn).put(rc));
            rs = fall + i * 60L; rc = min[i]; rn = 1;
        }
        runs.put(new JSONArray().put(rs * 1000L).put(rn).put(rc));

        int wakeCount = 0;
        for (int i = 1; i < n; i++) if (min[i] == 4 && min[i - 1] != 4) wakeCount++;

        JSONObject bc = new JSONObject();
        for (Map.Entry<Integer, Integer> e : byCode.entrySet()) bc.put(String.valueOf(e.getKey()), e.getValue());

        JSONObject o = new JSONObject();
        o.put("src", "basic");
        o.put("v", 2);          // 2 = 只含真正的睡眠段，见 isStale
        o.put("fall", fall * 1000L);
        o.put("wake", wake * 1000L);
        o.put("bed", 0L);
        o.put("rise", 0L);
        o.put("score", 0);
        o.put("deepPart", 0);
        o.put("wakeCount", wakeCount);
        o.put("efficiency", 0);
        o.put("latency", 0);
        o.put("minHr", 0); o.put("maxHr", 0); o.put("avgHr", 0);
        o.put("minSpo", 0); o.put("maxSpo", 0); o.put("avgSpo", 0);
        o.put("avgBreath", 0); o.put("avgHrv", 0);
        o.put("runs", runs);
        o.put("byCode", bc);
        return o;
    }
}

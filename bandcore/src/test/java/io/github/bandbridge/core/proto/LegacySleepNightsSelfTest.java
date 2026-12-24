package io.github.bandbridge.core.proto;

import io.github.bandbridge.core.testing.T;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 自测 {@link LegacySleepNights}：老款手环的基础睡眠段 → 一晚一晚（跟 TruSleep 一样的 JSON 形状）。 */
public final class LegacySleepNightsSelfTest {

    private LegacySleepNightsSelfTest() {}

    private static final long T0 = 1764000000L;   // 某天 00:00 左右，秒

    public static void run() throws Exception {
        T.group("LegacySleepNights（Band 7 基础睡眠拼成一晚）");

        T.eq("空输入 ⇒ 没有晚", 0, LegacySleepNights.build(new ArrayList<>()).size());
        T.eq("0x07 ⇒ 深睡 3", 3, LegacySleepNights.codeOf(0x07));
        T.eq("0x06 ⇒ 浅睡 1", 1, LegacySleepNights.codeOf(0x06));

        // 一晚：浅 60 分 → 醒 10 分（空档）→ 深 30 分 → 浅 20 分；早上 2 小时后小睡 15 分
        List<LegacySleepNights.Seg> in = new ArrayList<>();
        in.add(new LegacySleepNights.Seg(T0, T0 + 60 * 60, 0x06));
        in.add(new LegacySleepNights.Seg(T0 + 70 * 60, T0 + 100 * 60, 0x07));
        in.add(new LegacySleepNights.Seg(T0 + 100 * 60, T0 + 120 * 60, 0x06));
        in.add(0, in.remove(2));   // 打乱顺序，build 要自己排
        long nap0 = T0 + 120 * 60 + 2 * 3600;
        in.add(new LegacySleepNights.Seg(nap0, nap0 + 15 * 60, 0x06));

        List<JSONObject> out = LegacySleepNights.build(in);
        T.eq("夜里一觉 + 一次小睡 = 2 条", 2, out.size());
        JSONObject n = out.get(0);
        T.eq("入睡 = 第一段开始（毫秒）", T0 * 1000L, n.optLong("fall", -1));
        T.eq("醒来 = 最后一段结束", (T0 + 120 * 60) * 1000L, n.optLong("wake", -1));
        JSONObject bc = n.optJSONObject("byCode");
        T.eq("浅睡 80 分", 80, bc.optInt("1", -1));
        T.eq("深睡 30 分", 30, bc.optInt("3", -1));
        T.eq("中间空档 10 分记清醒", 10, bc.optInt("4", -1));
        T.eq("醒来 1 次", 1, n.optInt("wakeCount", -1));
        T.eq("来源标 basic", "basic", n.optString("src"));
        JSONArray runs = n.optJSONArray("runs");
        T.eq("4 段：浅 / 醒 / 深 / 浅", 4, runs.length());
        T.eq("第 3 段是深睡", 3, ((JSONArray) runs.get(2)).get(2));
        T.eq("第 3 段 30 分", 30, ((JSONArray) runs.get(2)).get(1));
        T.eq("小睡 15 分", 15, out.get(1).optJSONObject("byCode").optInt("1", -1));

        // Band 6 真机日志：types={1=11, 8=1}，共 35 分钟，散在 13 小时里 ⇒ 以前拼成 5 觉，其实一段睡眠都没有
        List<LegacySleepNights.Seg> junk = new ArrayList<>();
        for (int i = 0; i < 12; i++) junk.add(new LegacySleepNights.Seg(T0 + i * 3900, T0 + i * 3900 + 180, i == 11 ? 8 : 1));
        T.eq("类型 1 / 8 不是睡眠 ⇒ 没有晚", 0, LegacySleepNights.build(junk).size());

        // sleep_state.bin：GB 自带样本 (1,2)(3,5)
        byte[] st = new byte[32];
        st[0] = 1; st[4] = 2; st[16] = 3; st[20] = 5;
        List<LegacySleepNights.Seg> ps = LegacySleepNights.parseSleepState(st);
        T.eq("sleep_state 两条", 2, ps.size());
        T.eq("第 2 条开始", 3L, ps.get(1).start);
        T.eq("第 2 条结束", 5L, ps.get(1).end);
        T.eq("空文件", 0, LegacySleepNights.parseSleepState(new byte[0]).size());

        List<LegacySleepNights.Seg> state = new ArrayList<>();
        state.add(new LegacySleepNights.Seg(T0, T0 + 7 * 3600, 0x06));
        T.eq("只有状态碎片 ⇒ 用 sleep_state 那一觉", 1, LegacySleepNights.combine(junk, state).size());
        List<LegacySleepNights.Seg> night2h = new ArrayList<>();
        night2h.add(new LegacySleepNights.Seg(T0, T0 + 120 * 60, 0x06));
        T.eq("基础睡眠已占大半 ⇒ 重叠的 sleep_state 不重复算", in.size(), LegacySleepNights.combine(in, night2h).size());

        // 整晚 7 小时里基础睡眠只有 20 分钟 ⇒ 补成完整一晚，不丢
        List<LegacySleepNights.Seg> few = new ArrayList<>();
        few.add(new LegacySleepNights.Seg(T0 + 3600, T0 + 3600 + 20 * 60, 0x07));
        List<JSONObject> filled = LegacySleepNights.build(LegacySleepNights.combine(few, state));
        T.eq("补全后是一晚", 1, filled.size());
        T.eq("补全后浅睡 400 分", 400, filled.get(0).optJSONObject("byCode").optInt("1", -1));
        T.eq("补全后深睡 20 分", 20, filled.get(0).optJSONObject("byCode").optInt("3", -1));

        // Band 6 12-24：睡到 7:47，醒 3 分钟（类型 8），又睡 ⇒ 显示 3 分钟清醒，不切成两觉
        List<LegacySleepNights.Seg> woke = new ArrayList<>();
        woke.add(new LegacySleepNights.Seg(T0, T0 + 309 * 60, 0x06));
        woke.add(new LegacySleepNights.Seg(T0 + 309 * 60, T0 + 312 * 60, LegacySleepNights.AWAKE));
        woke.add(new LegacySleepNights.Seg(T0 + 312 * 60, T0 + 331 * 60, 0x06));
        List<JSONObject> wn = LegacySleepNights.build(woke);
        T.eq("中途醒 ⇒ 还是一晚", 1, wn.size());
        T.eq("清醒 3 分", 3, wn.get(0).optJSONObject("byCode").optInt("4", -1));
        T.eq("醒来 1 次", 1, wn.get(0).optInt("wakeCount", -1));
        List<LegacySleepNights.Seg> part = new ArrayList<>(woke.subList(1, 3));
        T.eq("用 sleep_state 补整晚时，清醒不被盖掉", 3,
                LegacySleepNights.build(LegacySleepNights.combine(part, state)).get(0).optJSONObject("byCode").optInt("4", -1));

        JSONObject whole = new JSONObject().put("src", "basic").put("fall", T0 * 1000L).put("wake", (T0 + 8 * 3600) * 1000L);
        JSONObject half = new JSONObject().put("src", "basic").put("fall", (T0 + 3 * 3600) * 1000L).put("wake", (T0 + 8 * 3600) * 1000L);
        JSONObject nap = new JSONObject().put("src", "basic").put("fall", (T0 + 12 * 3600) * 1000L).put("wake", (T0 + 13 * 3600) * 1000L);
        T.eq("只拉到后半夜 ⇒ 是同一觉", true, LegacySleepNights.sameSleep(whole, half));
        T.eq("只拉到后半夜 ⇒ 留完整的", true, LegacySleepNights.keepOld(whole, half));
        T.eq("先存半夜、后拉到整晚 ⇒ 换新的", false, LegacySleepNights.keepOld(half, whole));
        T.eq("午睡是另一觉", false, LegacySleepNights.sameSleep(whole, nap));

        JSONObject old = new JSONObject().put("src", "basic").put("byCode", new JSONObject().put("1", 35));
        T.eq("旧版存的、没有深睡 ⇒ 不可信", true, LegacySleepNights.isStale(old));
        old.put("byCode", new JSONObject().put("1", 35).put("3", 20));
        T.eq("旧版存的、有深睡 ⇒ 留着", false, LegacySleepNights.isStale(old));
        T.eq("新版拼的 ⇒ 留着", false, LegacySleepNights.isStale(n));
        T.eq("科学睡眠（没有 src）⇒ 不碰", false, LegacySleepNights.isStale(new JSONObject()));
    }
}

package io.github.bandbridge.core.proto;

import io.github.bandbridge.core.testing.T;

/** 自测 {@link MinuteBackfill}：漏页重拉、定期回看、同一分钟合并。 */
public final class MinuteBackfillSelfTest {

    private MinuteBackfillSelfTest() {}

    public static void run() {
        T.group("分钟数据补拉");
        MinuteBackfill b = new MinuteBackfill();
        long now = 1_800_000_000L;
        long f = b.from(now - 600, now);
        T.eq("刚启动先回看 24 小时", now - 86400, f);
        b.done(f, now, true);

        now += 60;
        T.eq("平时只看 10 分钟", now - 600, b.from(now - 600, now));
        long failed = now - 7200;                       // 断线两小时后重连，这次有页没拉到
        b.from(failed, now);
        b.done(failed, now, false);
        now += 60;
        f = b.from(now - 600, now);
        T.eq("有页失败，下一轮从那次的起点重拉", failed, f);
        b.done(f, now, true);
        now += 60;
        T.eq("拉全以后恢复 10 分钟", now - 600, b.from(now - 600, now));

        b.done(failed, now, false);
        for (int i = 0; i < MinuteBackfill.MAX_RETRY; i++) { f = b.from(now - 600, now); T.eq("重试 " + (i + 1), failed, f); b.done(f, now, false); }
        T.eq("一直失败就不再没完没了重拉", now - 600, b.from(now - 600, now));

        now += 6 * 3600;
        f = b.from(now - 600, now);
        T.eq("6 小时后再回看 24 小时", now - 86400, f);
        b.done(f, now, false);
        T.eq("回看失败也会重试", now - 86400, b.from(now - 600, now));
        T.eq("首次同步的 3 天不会被缩短", now - 3 * 86400, b.from(now - 3 * 86400, now));

        T.group("同一分钟合并");
        T.eq("新读数缺心率时留旧的", "[72, 97, 12, 60]",
                java.util.Arrays.toString(MinuteBackfill.merge(new int[]{72, 0, 5, 60}, new int[]{0, 97, 12, 0})));
        T.eq("新读数有值用新的", "[80, 0, 0, 0]",
                java.util.Arrays.toString(MinuteBackfill.merge(new int[]{72, 0, 0, 0}, new int[]{80, 0, 0, 0})));
    }
}

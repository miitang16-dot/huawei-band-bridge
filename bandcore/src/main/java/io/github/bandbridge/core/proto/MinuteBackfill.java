package io.github.bandbridge.core.proto;

/**
 * 分钟数据「从哪里开始拉」，以及同一分钟拉到两次时怎么合并。纯逻辑，不碰 Android。
 *
 * <p>平时只回看最近 10 分钟。这样有两种情况会永久漏掉：某一页没拉到、后面的页却成功了；
 * 或者手环比 10 分钟更晚才补上记录。所以：</p>
 * <ul>
 *   <li>有页失败 ⇒ 下一轮从那次的起点重拉，最多连着重试 {@link #MAX_RETRY} 次；</li>
 *   <li>每 6 小时（以及 App 刚启动时）回看最近 24 小时。</li>
 * </ul>
 */
public final class MinuteBackfill {

    static final int MAX_RETRY = 5;
    static final long LOOKBACK_SEC = 86400L;
    static final long EVERY_SEC = 6 * 3600L;

    private long gapFrom;       // 有页失败的那次从哪里开始；0 = 没有
    private int retries;
    private long lastFullAt;    // 上次完整回看 24 小时的时刻
    private boolean full;

    /** @param normalFrom 平时会用的起点（秒） */
    public long from(long normalFrom, long now) {
        long from = normalFrom;
        full = lastFullAt == 0 || now - lastFullAt >= EVERY_SEC;
        if (full) from = Math.min(from, now - LOOKBACK_SEC);
        if (gapFrom > 0) from = Math.min(from, gapFrom);
        return from;
    }

    /** 这一轮拉完了。{@code complete} = 页数问到了，而且每一页都拿到了。 */
    public void done(long from, long now, boolean complete) {
        if (full) lastFullAt = now;   // 失败的由 gapFrom 接着重试
        if (complete) { gapFrom = 0; retries = 0; return; }
        if (gapFrom == 0) { gapFrom = from; retries = 0; }
        else if (++retries >= MAX_RETRY) { gapFrom = 0; retries = 0; }
    }

    /** 同一分钟 {hr, spo, steps, rhr} 两次读数：新的有值就用新的，新的是 0（没有）就留旧的。 */
    public static int[] merge(int[] old, int[] now) {
        if (old == null) return now;
        int[] out = now.clone();
        for (int i = 0; i < out.length; i++) if (out[i] == 0) out[i] = old[i];
        return out;
    }
}

package io.github.bandbridge;

import android.app.Notification;
import android.content.Context;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import io.github.bandbridge.core.Probe;

import java.util.HashMap;
import java.util.Map;

/**
 * ★0.1.19 手机通知 → 手环（bandcore {@code BandSession.pushNotification}）。
 *
 * 「通知使用权」跟手环音乐页用的是同一个 —— 所以入口就在 {@link MediaListener}。
 * 过滤（宁可不推，也不要刷屏）：
 * <ul>
 *   <li>自己的通知、系统界面、常驻（ongoing / 前台服务）、分组摘要、不可清除的</li>
 *   <li>媒体通知（正在播放那条）—— 手环的音乐页已经管这个了</li>
 *   <li>来电（CATEGORY_CALL）—— Gadgetbridge 那边 Band 10 上「来电响不停」还没修好（issue #5360），先不碰</li>
 *   <li>标题和正文都空的</li>
 *   <li>同一个「包名 | 标题 | 正文」20 秒内只推一次（微信重发同一条通知很常见）</li>
 * </ul>
 * 手环没连上时不排队，直接丢（下次想说可以加队列）。
 */
final class NotifRelay {

    private static final long DEDUP_MS = 20_000L;
    private static final Map<String, Long> SEEN = new HashMap<>();
    private static final String SELF = "io.github.bandbridge";

    private NotifRelay() {}

    static void onPosted(Context c, StatusBarNotification sbn) {
        try {
            if (sbn == null) return;
            BandService s = BandService.instance;
            if (s == null || s.session == null || !s.session.isReady()) return;   /* 手环没连上：丢 */

            String pkg = sbn.getPackageName() == null ? "" : sbn.getPackageName();
            if (pkg.isEmpty() || SELF.equals(pkg) || pkg.startsWith("com.android.systemui")) return;

            Notification n = sbn.getNotification();
            if (n == null || n.extras == null) return;

            int flags = n.flags;
            if ((flags & Notification.FLAG_ONGOING_EVENT) != 0) return;
            if ((flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
            if ((flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) return;
            if (!sbn.isClearable()) return;

            if (Notification.CATEGORY_CALL.equals(n.category)) return;
            if (Notification.CATEGORY_TRANSPORT.equals(n.category)) return;
            if (Notification.CATEGORY_SERVICE.equals(n.category)) return;

            Bundle ex = n.extras;
            if (ex.containsKey("android.mediaSession")) return;

            String title = str(ex, Notification.EXTRA_TITLE);
            String body = str(ex, Notification.EXTRA_BIG_TEXT);
            if (body.isEmpty()) body = str(ex, Notification.EXTRA_TEXT);
            if (title.isEmpty() && body.isEmpty()) return;
            if (title.isEmpty()) title = appLabel(c, pkg);
            String sender = str(ex, Notification.EXTRA_SUB_TEXT);

            String key = pkg + "|" + title + "|" + body;
            long now = System.currentTimeMillis();
            Long prev = SEEN.get(key);
            if (prev != null && now - prev < DEDUP_MS) return;
            SEEN.put(key, now);
            if (SEEN.size() > 200) SEEN.clear();

            /* ★0.1.20：Gadgetbridge 的 getNotificationKey 口径 "0|包名|id||0" + channelId / category / when
               （缺了这些手环回「成功」但不显示） */
            String nKey = sbn.getKey() == null || sbn.getKey().isEmpty()
                    ? ("0|" + pkg + "|" + sbn.getId() + "||0") : sbn.getKey();
            String chId = "";
            try { chId = n.getChannelId() == null ? "" : n.getChannelId(); } catch (Throwable ignored) { }
            boolean ok = s.session.pushNotification(title, sender, body, pkg,
                    io.github.bandbridge.core.proto.packets.Notifications.NotificationType.generic,
                    n.category == null ? "" : n.category, chId, nKey, sbn.getId(), sbn.getPostTime());
            /* 只记包名和字数 —— 不把她的聊天内容写进诊断信息 */
            Probe.post("hwnotif", (ok ? "push " : "drop ") + pkg + " | t=" + title.length() + " b=" + body.length()
                    + " ch=" + chId + " id=" + sbn.getId());
        } catch (Throwable ignored) { }
    }

    /** ★0.1.22 T11：手机上清掉通知 ⇒ 手环上也收掉（0x02/0x06，跟推送同一套过滤 / key 口径）。 */
    static void onRemoved(Context c, StatusBarNotification sbn) {
        try {
            if (sbn == null) return;
            BandService s = BandService.instance;
            if (s == null || s.session == null || !s.session.isReady()) return;
            String pkg = sbn.getPackageName() == null ? "" : sbn.getPackageName();
            if (pkg.isEmpty() || SELF.equals(pkg) || pkg.startsWith("com.android.systemui")) return;
            Notification n = sbn.getNotification();
            if (n == null || n.extras == null) return;
            int flags = n.flags;
            if ((flags & Notification.FLAG_ONGOING_EVENT) != 0) return;
            if ((flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
            if ((flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) return;
            if (Notification.CATEGORY_CALL.equals(n.category)) return;
            if (Notification.CATEGORY_TRANSPORT.equals(n.category)) return;
            if (Notification.CATEGORY_SERVICE.equals(n.category)) return;
            if (n.extras.containsKey("android.mediaSession")) return;
            String nKey = sbn.getKey() == null || sbn.getKey().isEmpty()
                    ? ("0|" + pkg + "|" + sbn.getId() + "||0") : sbn.getKey();
            String chId = "";
            try { chId = n.getChannelId() == null ? "" : n.getChannelId(); } catch (Throwable ignored) { }
            s.session.removeNotification(
                    io.github.bandbridge.core.proto.packets.Notifications.NotificationType.generic,
                    pkg, nKey, sbn.getId(), chId, n.category == null ? "" : n.category);
        } catch (Throwable ignored) { }
    }

    private static String str(Bundle ex, String key) {
        try {
            CharSequence cs = ex.getCharSequence(key);
            return cs == null ? "" : cs.toString().trim();
        } catch (Throwable t) { return ""; }
    }

    private static String appLabel(Context c, String pkg) {
        try {
            CharSequence cs = c.getPackageManager().getApplicationLabel(
                    c.getPackageManager().getApplicationInfo(pkg, 0));
            return cs == null ? pkg : cs.toString();
        } catch (Throwable t) { return pkg; }
    }
}

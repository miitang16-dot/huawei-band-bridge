package io.github.bandbridge;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Only exists so Android lets us see the active media sessions (title / artist / play state)
 * once the user grants "notification access". We do not read or store any notification.
 *
 * ★0.1.19：顺手把手机通知推到手环（{@link NotifRelay} → BandSession.pushNotification）。
 *
 * ★0.1.18：系统把监听器连上（= 用户刚给了「通知使用权」）时，叫 BandService 重新接一次
 *   —— 之前 Media.start() 只在服务 onCreate 跑一次，那时没权限就直接放弃了，之后也不会重来 ✗
 */
public class MediaListener extends NotificationListenerService {

    /** ★0.1.19 手机收到的通知 → 手环（过滤/去重在 NotifRelay 里） */
    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        try { NotifRelay.onPosted(this, sbn); } catch (Throwable ignored) { }
    }

    /** ★0.1.22 手机上清掉的通知 → 手环也收掉（0x02/0x06） */
    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        try { NotifRelay.onRemoved(this, sbn); } catch (Throwable ignored) { }
    }

    @Override public void onListenerConnected() {
        try {
            BandService s = BandService.instance;
            if (s != null) s.mediaRecheck();
            else KeepAlive.ensureRunning(this, "media");
        } catch (Throwable ignored) { }
    }
}

package io.github.bandbridge;

import android.service.notification.NotificationListenerService;

/**
 * Only exists so Android lets us see the active media sessions (title / artist / play state)
 * once the user grants "notification access". We do not read or store any notification.
 *
 * ★0.1.18：系统把监听器连上（= 用户刚给了「通知使用权」）时，叫 BandService 重新接一次
 *   —— 之前 Media.start() 只在服务 onCreate 跑一次，那时没权限就直接放弃了，之后也不会重来 ✗
 */
public class MediaListener extends NotificationListenerService {
    @Override public void onListenerConnected() {
        try {
            BandService s = BandService.instance;
            if (s != null) s.mediaRecheck();
            else KeepAlive.ensureRunning(this, "media");
        } catch (Throwable ignored) { }
    }
}

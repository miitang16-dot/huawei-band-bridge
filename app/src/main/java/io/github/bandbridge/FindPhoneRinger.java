package io.github.bandbridge;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

import io.github.bandbridge.core.Probe;

/**
 * ★0.1.22 手环上的「找手机」（0x0b/0x01 start=true）→ 手机响铃 + 震动，最长 30 秒自动停。
 *
 * <p>用系统默认来电铃声（{@link RingtoneManager#TYPE_RINGTONE}）⇒ 跟手机自己的静音 / 勿扰设置一致，
 * 不会绕过系统把她吓一跳。震动用波形（0, 800ms 震, 500ms 停，循环）。</p>
 *
 * <p>停下来的三条路：手环再按一下（0x0b/0x01 start=false）、到 30 秒、App 被叫停。
 * 停下来时告诉手环一声（bandcore 的 {@code sendFindPhoneStop()} → 0x0b/0x02）。</p>
 *
 * <p>⚠️ 没在真机上验过响铃（0.1.22 只编译过）。</p>
 */
final class FindPhoneRinger {

    private static final long TIMEOUT_MS = 30_000L;
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static Ringtone ringtone;
    private static Vibrator vibrator;
    private static boolean ringing;

    private FindPhoneRinger() { }

    private static final Runnable TIMEOUT = () -> {
        stopInternal(null, true);
        try { Probe.post("hwfindphone", "auto stop after 30s"); } catch (Throwable ignored) { }
    };

    static void start(Context ctx) {
        final Context app = ctx.getApplicationContext();
        H.post(() -> {
            stopInternal(app, false);
            try {
                Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                if (uri != null) {
                    ringtone = RingtoneManager.getRingtone(app, uri);
                    if (ringtone != null) {
                        ringtone.setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build());
                        ringtone.play();
                    }
                }
            } catch (Throwable t) {
                try { Probe.post("hwfindphone", "ringtone fail | " + t.getMessage()); } catch (Throwable ignored) { }
            }
            try {
                Vibrator v;
                if (Build.VERSION.SDK_INT >= 31) {
                    VibratorManager vm = (VibratorManager) app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                    v = vm == null ? null : vm.getDefaultVibrator();
                } else {
                    v = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
                }
                if (v != null && v.hasVibrator()) {
                    long[] pattern = { 0, 800, 500 };
                    if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, 0));
                    else v.vibrate(pattern, 0);
                    vibrator = v;
                }
            } catch (Throwable ignored) { }
            ringing = true;
            H.removeCallbacks(TIMEOUT);
            H.postDelayed(TIMEOUT, TIMEOUT_MS);
            try { Probe.post("hwfindphone", "ringing (max 30s)"); } catch (Throwable ignored) { }
        });
    }

    static void stop(Context ctx) {
        final Context app = ctx.getApplicationContext();
        H.post(() -> stopInternal(app, true));
    }

    private static void stopInternal(Context app, boolean notifyBand) {
        H.removeCallbacks(TIMEOUT);
        try { if (ringtone != null) ringtone.stop(); } catch (Throwable ignored) { }
        ringtone = null;
        try { if (vibrator != null) vibrator.cancel(); } catch (Throwable ignored) { }
        vibrator = null;
        boolean was = ringing;
        ringing = false;
        if (was) {
            try { Probe.post("hwfindphone", "stopped"); } catch (Throwable ignored) { }
            if (notifyBand) {
                try {
                    BandService s = BandService.instance;
                    if (s != null && s.session != null) s.session.sendFindPhoneStop();
                } catch (Throwable ignored) { }
            }
        }
    }
}

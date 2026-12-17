package io.github.bandbridge;

import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.KeyEvent;

import org.json.JSONObject;

import java.util.List;

/**
 * Phone playback ⇄ band music page.
 *  - With notification access granted (MediaListener): reads the active player's title / artist / state
 *    and controls it through its MediaController.
 *  - Without it: buttons still work through media key events; the band just shows no title.
 */
final class Media {

    interface Changed { void onChanged(); }

    private final Context app;
    private final Changed changed;
    private final Handler h = new Handler(Looper.getMainLooper());
    private MediaController cur;
    private MediaSessionManager msm;

    private final MediaController.Callback cb = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) { changed.onChanged(); }
        @Override public void onMetadataChanged(MediaMetadata metadata) { changed.onChanged(); }
        @Override public void onSessionDestroyed() { pick(null); }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsCb = this::pick;

    Media(Context c, Changed changed) { this.app = c.getApplicationContext(); this.changed = changed; }

    static boolean hasAccess(Context c) {
        String s = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(c.getPackageName());
    }

    void start() {
        if (msm != null) return;                                   /* 已经接过一次了，别重复注册 */
        if (!hasAccess(app)) { probe("start | no access"); return; }
        try {
            msm = (MediaSessionManager) app.getSystemService(Context.MEDIA_SESSION_SERVICE);
            ComponentName cn = new ComponentName(app, MediaListener.class);
            msm.addOnActiveSessionsChangedListener(sessionsCb, cn, h);
            List<MediaController> l = msm.getActiveSessions(cn);
            probe("start | ok sessions=" + (l == null ? 0 : l.size()) + " nowPlaying=" + (l != null && !l.isEmpty()));
            pick(l);
        } catch (Throwable t) { probe("start fail | " + t.getClass().getSimpleName()); }
    }

    /** ★0.1.18【她 2026-12-17：「我前端放歌手环显示歌名，手机放歌不显示」】——
       病：Media.start() 只在 BandService.onCreate 跑一次；那时还没给「通知使用权」的话
           它直接 return，msm 永远是 null ⇒ 之后用户把权限开了，也【不会重新接上】✗
           （界面上的「去开启」按钮只跳系统设置，回来没人重新 start）
       修：权限一开（NotificationListenerService.onListenerConnected）或界面回来（onResume）
           就调这里：没接过 ⇒ 补 start()；接过 ⇒ 重新拉一次当前会话。*/
    void recheck() {
        if (!hasAccess(app)) { stop(); return; }
        if (msm == null) { start(); return; }
        try {
            ComponentName cn = new ComponentName(app, MediaListener.class);
            pick(msm.getActiveSessions(cn));
        } catch (Throwable ignored) { }
    }

    private String lastProbe = "";
    private void probe(String what) {
        try { if (!what.equals(lastProbe)) { lastProbe = what; io.github.bandbridge.core.Probe.post("hwmusic", what); } } catch (Throwable ignored) { }
    }

    void stop() {
        try { if (msm != null) msm.removeOnActiveSessionsChangedListener(sessionsCb); } catch (Throwable ignored) { }
        if (cur != null) { try { cur.unregisterCallback(cb); } catch (Throwable ignored) { } cur = null; }
        msm = null;     /* ★0.1.18 清掉 ⇒ 之后权限再给（recheck）能重新 start ✓ */
    }

    private void pick(List<MediaController> list) {
        MediaController best = null;
        if (list != null) for (MediaController m : list) {
            PlaybackState st = m.getPlaybackState();
            if (best == null || (st != null && st.getState() == PlaybackState.STATE_PLAYING)) best = m;
        }
        if (cur != null) { try { cur.unregisterCallback(cb); } catch (Throwable ignored) { } }
        cur = best;
        if (cur != null) { try { cur.registerCallback(cb, h); } catch (Throwable ignored) { } }
        probe("pick | n=" + (list == null ? 0 : list.size()) + " cur=" + (cur != null) + " hasAccess=" + hasAccess(app));
        changed.onChanged();
    }

    /** {title, artist, playing} or null */
    JSONObject nowPlaying() {
        MediaController m = cur;
        if (m == null) { probe("np | cur=null hasAccess=" + hasAccess(app)); return null; }
        try {
            MediaMetadata md = m.getMetadata();
            PlaybackState st = m.getPlaybackState();
            JSONObject o = new JSONObject();
            o.put("title", md == null ? "" : String.valueOf(md.getString(MediaMetadata.METADATA_KEY_TITLE)));
            o.put("artist", md == null ? "" : String.valueOf(md.getString(MediaMetadata.METADATA_KEY_ARTIST)));
            o.put("playing", st != null && st.getState() == PlaybackState.STATE_PLAYING);
            probe("np | title=" + (o.optString("title", "").length() > 0 ? "yes" : "empty") + " playing=" + o.optBoolean("playing", false));
            return o;
        } catch (Throwable t) { return null; }
    }

    /** 1 play, 2 pause, 3 previous, 4 next, 5 volume up, 6 volume down */
    void button(int b) {
        AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        if (b == 5) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0); return; }
        if (b == 6) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0); return; }
        MediaController m = cur;
        if (m != null) {
            MediaController.TransportControls tc = m.getTransportControls();
            switch (b) { case 1: tc.play(); return; case 2: tc.pause(); return; case 3: tc.skipToPrevious(); return; case 4: tc.skipToNext(); return; default: return; }
        }
        int key = b == 1 ? KeyEvent.KEYCODE_MEDIA_PLAY : b == 2 ? KeyEvent.KEYCODE_MEDIA_PAUSE : b == 3 ? KeyEvent.KEYCODE_MEDIA_PREVIOUS : b == 4 ? KeyEvent.KEYCODE_MEDIA_NEXT : 0;
        if (key == 0) return;
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
    }
}

package io.github.bandbridge.core.data;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** 逐拍间隔（RRI）存档（filesDir/hw_rri.json）：一次「心跳直播」一条，留 30 天、最多 500 次。 */
public final class RriStore {

    private static final int KEEP_DAYS = 30;
    private static final int KEEP_COUNT = 500;

    private final File file;

    public RriStore(Context app) { this.file = new File(app.getFilesDir(), "hw_rri.json"); }

    /** 追加一次测量。写失败抛出来，让调用方记进日志。 */
    public synchronized void add(JSONObject rec) throws Exception {
        JSONArray old = load();
        long cut = System.currentTimeMillis() - KEEP_DAYS * 86400_000L;
        JSONArray out = new JSONArray();
        for (int i = Math.max(0, old.length() - (KEEP_COUNT - 1)); i < old.length(); i++) {
            JSONObject o = old.getJSONObject(i);
            if (o.getLong("start") >= cut) out.put(o);
        }
        out.put(rec);
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream os = new FileOutputStream(tmp)) { os.write(out.toString().getBytes(StandardCharsets.UTF_8)); }
        if (!tmp.renameTo(file)) { file.delete(); if (!tmp.renameTo(file)) throw new java.io.IOException("rename"); }
    }

    private JSONArray load() {
        try {
            if (!file.exists()) return new JSONArray();
            byte[] b = new byte[(int) file.length()];
            try (FileInputStream in = new FileInputStream(file)) { int n = 0; while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; } }
            return new JSONArray(new String(b, StandardCharsets.UTF_8));
        } catch (Throwable t) { return new JSONArray(); }
    }
}

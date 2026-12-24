package io.github.bandbridge;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Base64;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.github.bandbridge.core.Probe;

/**
 * 定时自动导出：每隔几小时把本机存档写到用户指定的地方，给她自己拿去分析。
 *
 * <p>两种去处：
 * <ul>
 *   <li><b>手机上的文件夹</b>：用系统的「选择文件夹」（SAF）选一个目录，坚果云 / Syncthing 之类的同步盘盯着它就能同步走；</li>
 *   <li><b>WebDAV</b>：直接 PUT 上去（坚果云是 https://dav.jianguoyun.com/dav/ ，密码用「第三方应用管理」里生成的应用密码）。</li>
 * </ul>
 *
 * <p>写出来的样子（都在「手环桥」子目录里）：
 * <pre>
 *   HuaweiBandBridge/
 *     bandbridge-latest.json     所有存档原样打包，每次覆盖
 *     samples/2026-12-11.csv     每分钟数据，一天一个文件
 *     sleep/2026-12-11.csv       睡眠分段
 *     trusleep/2026-12-11.csv    科学睡眠（按入睡那天）
 *     rri/2026-12-11.csv         逐拍间隔（每次心跳直播的全部样本）
 *     stress/…  emotion/…        压力 / 情绪
 * </pre>
 * 每个文件的内容记一个指纹，下次只写变了的（新的一天、今天多出来的数据、手环晚到的数据）。
 * 手机里分钟数据只留 10 天，所以导出过的老日子在对方那里会一直留着，不会被删。
 *
 * <p>定时靠系统的 JobScheduler（每小时醒一次看看到没到点），后台保活的 15 分钟看门狗也会顺手检查一下，
 * 华为手机把 Job 推迟时也不至于一直不导。没有第三方库。
 */
final class AutoExport {

    static final String SP = "autoexport";
    static final String DIR = "HuaweiBandBridge";
    static final String TARGET_FOLDER = "folder", TARGET_DAV = "webdav";
    static final int[] HOURS = {6, 12, 24};

    private static final int JOB_PERIODIC = 4101, JOB_NOW = 4102;
    private static final String STATE_FILE = "autoexport_state.json";
    private static final Object LOCK = new Object();

    private AutoExport() {}

    /* ── 设置 ── */

    static SharedPreferences sp(Context c) { return c.getSharedPreferences(SP, Context.MODE_PRIVATE); }
    static boolean enabled(Context c) { return sp(c).getBoolean("on", false); }
    static String target(Context c) { return sp(c).getString("target", TARGET_FOLDER); }
    static int everyHours(Context c) { return sp(c).getInt("hours", 24); }
    static String treeUri(Context c) { return sp(c).getString("tree", ""); }
    static String davUrl(Context c) { return sp(c).getString("davUrl", ""); }
    static String davUser(Context c) { return sp(c).getString("davUser", ""); }
    static String davPass(Context c) { return sp(c).getString("davPass", ""); }

    /** 去处有没有设好（文件夹选了 / WebDAV 三项都填了）。 */
    static boolean configured(Context c) {
        if (TARGET_DAV.equals(target(c))) return !davUrl(c).isEmpty() && !davUser(c).isEmpty() && !davPass(c).isEmpty();
        return !treeUri(c).isEmpty();
    }

    /** 开关、去处、频率改了以后调一下：重排定时任务。 */
    static void reschedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (!enabled(c) || !configured(c)) { js.cancel(JOB_PERIODIC); return; }
        JobInfo.Builder b = new JobInfo.Builder(JOB_PERIODIC, new ComponentName(c, Job.class))
                .setPeriodic(60 * 60_000L, 30 * 60_000L)
                .setPersisted(true);
        if (TARGET_DAV.equals(target(c))) b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
        try { js.schedule(b.build()); } catch (Throwable t) { Probe.post("autoexport", "schedule failed | " + t); }
    }

    /** 看门狗 / 开机时顺手调：到点了就排一个马上跑的 Job（Job 会自己再确认一次到没到点）。 */
    static void kick(Context c) {
        if (!due(c)) return;
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        for (JobInfo j : js.getAllPendingJobs()) if (j.getId() == JOB_NOW) return;
        JobInfo.Builder b = new JobInfo.Builder(JOB_NOW, new ComponentName(c, Job.class)).setOverrideDeadline(60_000L);
        if (TARGET_DAV.equals(target(c))) b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
        try { js.schedule(b.build()); } catch (Throwable ignored) { }
    }

    /** 开着、设好了、离上次成功超过设定的间隔（留 10 分钟余量，免得刚好差一点又等一小时）。 */
    static boolean due(Context c) {
        if (!enabled(c) || !configured(c)) return false;
        long last = sp(c).getLong("okAt", 0);
        return System.currentTimeMillis() - last >= everyHours(c) * 3_600_000L - 10 * 60_000L;
    }

    /** 给 UI 的一行状态。 */
    static String status(Context c) {
        SharedPreferences p = sp(c);
        long ok = p.getLong("okAt", 0), at = p.getLong("runAt", 0);
        String msg = p.getString("msg", "");
        if (at == 0) return enabled(c) ? (configured(c) ? "还没跑过，到点会自己导出" : "还没设好导到哪里") : "关着";
        String when = new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(new Date(at));
        if (at == ok) return "上次 " + when + " · " + msg;
        return "上次 " + when + " 没成功：" + msg;
    }

    /* ── 跑一次 ── */

    static final class Outcome {
        int written, skipped;
        String error;
        String summary() {
            if (error != null) return error;
            if (written == 0) return "数据没变，没有要写的";
            return "写了 " + written + " 个文件" + (skipped > 0 ? "（" + skipped + " 个没变跳过）" : "");
        }
    }

    /**
     * 导出一次。工作线程调用。
     *
     * @param all true = 不管指纹，全部重写（对方那边被删了的时候用）
     */
    static Outcome run(Context ctx, boolean all) {
        Context c = ctx.getApplicationContext();
        Outcome o = new Outcome();
        synchronized (LOCK) {
            long now = System.currentTimeMillis();
            try {
                if (!configured(c)) throw new IOException("还没设好导到哪里");
                Sink sink = TARGET_DAV.equals(target(c))
                        ? new DavSink(davUrl(c), davUser(c), davPass(c))
                        : new TreeSink(c.getContentResolver(), Uri.parse(treeUri(c)));

                // 指纹按「去处」记：换了地方就当全新的，全部写一遍
                JSONObject state = loadState(c);
                String where = target(c) + "|" + (TARGET_DAV.equals(target(c)) ? davUrl(c) + "|" + davUser(c) : treeUri(c));
                if (all || !where.equals(state.optString("where"))) state = new JSONObject().put("where", where);
                JSONObject hashes = state.optJSONObject("h");
                if (hashes == null) state.put("h", hashes = new JSONObject());

                List<File> files = DataExport.dataFiles(c);
                if (files.isEmpty()) throw new IOException("还没有数据（先连上手环同步一次）");

                // 先写每天的 CSV，最后写总的 JSON
                for (File f : files) {
                    String base = DataExport.baseName(f);
                    Map<String, String> days;
                    try { days = DataExport.dailyCsv(DataExport.readText(f)); } catch (Throwable t) { continue; }
                    for (Map.Entry<String, String> e : days.entrySet()) {
                        String name = (e.getKey().isEmpty() ? "all" : e.getKey()) + ".csv";
                        String path = base + "/" + name;
                        byte[] data = e.getValue().getBytes(StandardCharsets.UTF_8);
                        String h = sha1(data);
                        if (h.equals(hashes.optString(path))) { o.skipped++; continue; }
                        sink.put(base, name, "text/csv", data);
                        hashes.put(path, h);
                        o.written++;
                        saveState(c, state);   // 中途断了，已经写好的下次不用重来
                    }
                }
                if (o.written > 0 || all || !hashes.has("bandbridge-latest.json")) {
                    byte[] json = DataExport.snapshotJson(files).getBytes(StandardCharsets.UTF_8);
                    sink.put(null, "bandbridge-latest.json", "application/json", json);
                    hashes.put("bandbridge-latest.json", "1");
                    o.written++;
                }
                saveState(c, state);
                sp(c).edit().putLong("runAt", now).putLong("okAt", now).putString("msg", o.summary()).apply();
                Probe.post("autoexport", "ok | " + o.summary());
            } catch (Throwable t) {
                o.error = friendly(t);
                sp(c).edit().putLong("runAt", now).putString("msg", o.error).apply();
                Probe.post("autoexport", "fail | " + t);
            }
        }
        return o;
    }

    /** 只测 WebDAV 能不能连上、账号对不对（建一下 HuaweiBandBridge 目录）。 */
    static String testDav(String url, String user, String pass) {
        try {
            new DavSink(url, user, pass).ensureRoot();
            return null;
        } catch (Throwable t) {
            return friendly(t);
        }
    }

    private static String friendly(Throwable t) {
        String m = t.getMessage();
        if (t instanceof java.net.UnknownHostException) return "连不上服务器（网络不通，或者地址写错了）";
        if (t instanceof java.net.SocketTimeoutException) return "服务器太久没回应，下次再试";
        if (t instanceof SecurityException) return "文件夹的权限没了，重新选一下文件夹";
        if (t instanceof javax.net.ssl.SSLException) return "HTTPS 握手失败：" + m;
        return m == null || m.isEmpty() ? t.getClass().getSimpleName() : m;
    }

    /* ── 去处 ── */

    private interface Sink {
        /** 写一个文件，已有就覆盖。sub 是子目录名（null = 放在 HuaweiBandBridge 根下）。 */
        void put(String sub, String name, String mime, byte[] data) throws IOException;
    }

    /** SAF 选的文件夹。没有 androidx，直接用 DocumentsContract。 */
    private static final class TreeSink implements Sink {
        private final ContentResolver cr;
        private final Uri tree;
        private final Map<String, Uri> dirs = new HashMap<>();
        private final Map<String, Map<String, Uri>> listing = new HashMap<>();

        TreeSink(ContentResolver cr, Uri tree) {
            this.cr = cr;
            this.tree = tree;
        }

        @Override public void put(String sub, String name, String mime, byte[] data) throws IOException {
            Uri dir = dir(DIR, rootDoc());
            if (sub != null) dir = dir(DIR + "/" + sub, dir);
            Uri file = children(dir).get(name);
            if (file == null) {
                // 用 octet-stream：有的系统看到 text/csv 会自作主张再加一个扩展名
                file = DocumentsContract.createDocument(cr, dir, "application/octet-stream", name);
                if (file == null) throw new IOException("建不了文件：" + name);
                children(dir).put(name, file);
            }
            OutputStream out = cr.openOutputStream(file, "wt");
            if (out == null) throw new IOException("打不开文件：" + name);
            try { out.write(data); } finally { out.close(); }
        }

        private Uri rootDoc() {
            return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        }

        /** 找到（没有就建）子目录；key 只是缓存用的路径。 */
        private Uri dir(String key, Uri parent) throws IOException {
            Uri d = dirs.get(key);
            if (d != null) return d;
            String name = key.substring(key.lastIndexOf('/') + 1);
            d = children(parent).get(name);
            if (d == null) {
                d = DocumentsContract.createDocument(cr, parent, DocumentsContract.Document.MIME_TYPE_DIR, name);
                if (d == null) throw new IOException("建不了文件夹：" + name);
                children(parent).put(name, d);
            }
            dirs.put(key, d);
            return d;
        }

        private Map<String, Uri> children(Uri dir) {
            String key = dir.toString();
            Map<String, Uri> m = listing.get(key);
            if (m != null) return m;
            m = new HashMap<>();
            Uri q = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dir));
            try (Cursor cur = cr.query(q, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (cur != null) while (cur.moveToNext()) {
                    m.put(cur.getString(1), DocumentsContract.buildDocumentUriUsingTree(tree, cur.getString(0)));
                }
            }
            listing.put(key, m);
            return m;
        }
    }

    /** WebDAV：MKCOL 建目录，PUT 覆盖文件。只认 https（App 不允许明文网络）。 */
    private static final class DavSink implements Sink {
        private final String base, auth;
        private final Set<String> made = new HashSet<>();

        DavSink(String url, String user, String pass) throws IOException {
            String u = url.trim();
            if (!u.startsWith("https://")) throw new IOException("WebDAV 地址要以 https:// 开头");
            this.base = u.endsWith("/") ? u : u + "/";
            this.auth = "Basic " + Base64.encodeToString((user.trim() + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        }

        void ensureRoot() throws IOException { mkcol(DIR + "/"); }

        @Override public void put(String sub, String name, String mime, byte[] data) throws IOException {
            ensureRoot();
            String path = DIR + "/";
            if (sub != null) { path += enc(sub) + "/"; mkcol(path); }
            HttpURLConnection h = open(path + enc(name), "PUT");
            h.setDoOutput(true);
            h.setRequestProperty("Content-Type", mime + "; charset=utf-8");
            h.setFixedLengthStreamingMode(data.length);
            try (OutputStream out = h.getOutputStream()) { out.write(data); }
            check(h, "上传 " + (sub == null ? "" : sub + "/") + name);
        }

        private void mkcol(String path) throws IOException {
            if (made.contains(path)) return;
            HttpURLConnection h = open(path, "MKCOL");
            int code = h.getResponseCode();
            drain(h);
            // 201 建好了；405 / 409(部分服务器) 表示已经有了
            if (code == 401 || code == 403) throw new IOException(authHint(code));
            if (code >= 400 && code != 405 && code != 409) throw new IOException("建目录 " + path + " 失败（HTTP " + code + "）");
            made.add(path);
        }

        private HttpURLConnection open(String path, String method) throws IOException {
            HttpURLConnection h = (HttpURLConnection) new URL(base + path).openConnection();
            h.setConnectTimeout(20_000);
            h.setReadTimeout(60_000);
            h.setRequestProperty("Authorization", auth);
            h.setRequestProperty("User-Agent", "HuaweiBandBridge/" + BuildInfo.VERSION);
            setMethod(h, method);
            return h;
        }

        private static void check(HttpURLConnection h, String what) throws IOException {
            int code = h.getResponseCode();
            drain(h);
            if (code == 401 || code == 403) throw new IOException(authHint(code));
            if (code == 507) throw new IOException("网盘空间满了");
            if (code >= 300) throw new IOException(what + " 失败（HTTP " + code + "）");
        }

        private static String authHint(int code) {
            return "账号或应用密码不对（HTTP " + code + "）。坚果云要用「账户信息 › 安全选项 › 第三方应用管理」里生成的应用密码";
        }

        private static void drain(HttpURLConnection h) {
            try {
                InputStream in = h.getResponseCode() >= 400 ? h.getErrorStream() : h.getInputStream();
                if (in != null) { byte[] b = new byte[4096]; while (in.read(b) >= 0) { } in.close(); }
            } catch (Throwable ignored) { }
            h.disconnect();
        }

        /** HttpURLConnection 只认标准方法，MKCOL 要绕一下。 */
        private static void setMethod(HttpURLConnection h, String method) throws IOException {
            try {
                h.setRequestMethod(method);
            } catch (java.net.ProtocolException notStandard) {
                try {
                    java.lang.reflect.Field f = HttpURLConnection.class.getDeclaredField("method");
                    f.setAccessible(true);
                    f.set(h, method);
                } catch (Throwable t) {
                    // 实在设不了：用 X-HTTP-Method-Override（坚果云不认，但别的服务器可能认）
                    h.setRequestMethod("POST");
                    h.setRequestProperty("X-HTTP-Method-Override", method);
                }
            }
        }

        private static String enc(String s) {
            try {
                return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
            } catch (Throwable t) {
                return s;
            }
        }
    }

    /* ── 指纹存档 ── */

    private static JSONObject loadState(Context c) {
        try {
            String raw = DataExport.readText(new File(c.getFilesDir(), STATE_FILE));
            if (raw != null) {
                JSONObject s = new JSONObject(raw);
                // 指纹只留最近 120 个日期左右，防止越攒越大（手机里的数据本来也只留 30~60 天）
                JSONObject h = s.optJSONObject("h");
                if (h != null && h.length() > 2000) {
                    List<String> keys = new ArrayList<>();
                    for (Iterator<String> it = h.keys(); it.hasNext(); ) keys.add(it.next());
                    java.util.Collections.sort(keys, (a, b) -> a.substring(a.indexOf('/') + 1).compareTo(b.substring(b.indexOf('/') + 1)));
                    for (int i = 0; i < keys.size() - 1500; i++) h.remove(keys.get(i));
                }
                return s;
            }
        } catch (Throwable ignored) { }
        return new JSONObject();
    }

    private static void saveState(Context c, JSONObject state) {
        try {
            File f = new File(c.getFilesDir(), STATE_FILE), tmp = new File(f.getPath() + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) { out.write(state.toString().getBytes(StandardCharsets.UTF_8)); }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f); }
        } catch (Throwable ignored) { }
    }

    private static String sha1(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return String.valueOf(java.util.Arrays.hashCode(data));
        }
    }

    /* ── 系统定时 ── */

    /** JobScheduler 叫醒这里；到点了才真导出。 */
    public static final class Job extends JobService {
        @Override public boolean onStartJob(JobParameters params) {
            Context c = getApplicationContext();
            if (!due(c)) return false;
            new Thread(() -> {
                Outcome o = run(c, false);
                jobFinished(params, o.error != null && params.getJobId() == JOB_NOW);
            }, "band-autoexport").start();
            return true;
        }

        @Override public boolean onStopJob(JobParameters params) { return true; }
    }
}

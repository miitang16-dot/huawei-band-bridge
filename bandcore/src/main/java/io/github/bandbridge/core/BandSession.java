package io.github.bandbridge.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import io.github.bandbridge.core.auth.AuthFlow;
import io.github.bandbridge.core.data.DeviceInit;
import io.github.bandbridge.core.data.DictStore;
import io.github.bandbridge.core.data.DictSync;
import io.github.bandbridge.core.data.FeatureUpload;
import io.github.bandbridge.core.data.HrLiveSession;
import io.github.bandbridge.core.data.SampleStore;
import io.github.bandbridge.core.data.SleepSync;
import io.github.bandbridge.core.data.StepSync;
import io.github.bandbridge.core.data.StressSync;
import io.github.bandbridge.core.data.TruSleepStore;
import io.github.bandbridge.core.data.TruSleepSync;
import io.github.bandbridge.core.data.WeatherSync;
import io.github.bandbridge.core.proto.HuaweiPacket;
import io.github.bandbridge.core.proto.HuaweiStressParser;
import io.github.bandbridge.core.proto.HuaweiTLV;
import io.github.bandbridge.core.proto.LegacySleepNights;
import io.github.bandbridge.core.proto.packets.Alarms;
import io.github.bandbridge.core.proto.packets.DataSync;
import io.github.bandbridge.core.proto.packets.DeviceConfig;
import io.github.bandbridge.core.proto.packets.FindPhone;
import io.github.bandbridge.core.proto.packets.FitnessData;
import io.github.bandbridge.core.proto.packets.HuaweiDataSyncCommon;
import io.github.bandbridge.core.proto.packets.MusicControl;
import io.github.bandbridge.core.proto.packets.Notifications;
import io.github.bandbridge.core.transport.HuaweiLink;
import io.github.bandbridge.core.transport.PacketAssembler;
import io.github.bandbridge.core.transport.RequestRunner;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * One connection to one Huawei band: scan → BLE link → HiChain auth → device init → sync loop,
 * plus answering what the band asks the phone for (phone info, weather, music, feature list).
 *
 * <p>Data is kept on the phone in small JSON stores (see {@link #samples()}, {@link #truSleep()},
 * {@link #stress()}, {@link #emotion()}). Nothing here touches the network; weather comes from
 * the app through {@link Hooks#weather()}.</p>
 *
 * <p>Threading: BLE callbacks only feed bytes in; a single worker thread runs auth, init and the
 * sync loop (one minute per round). Public methods are safe to call from any thread.</p>
 *
 * <p>Verified on a HUAWEI Band 10. The band must NOT be paired with the Huawei Health app at the
 * same time (unpair / factory-reset it first).</p>
 */
public final class BandSession {

    /** Things that differ per app. Every method may return null / do nothing. */
    public interface Hooks {
        /** Weather to push to the band (format: see {@link WeatherSync}), or null if you have none yet. */
        default JSONObject weather() { return null; }
        /** Called when the band wants weather and there is none (or it is older than 50 min). */
        default void weatherNeeded() { }
        /** Now playing on the phone: {title, artist, playing}. Null = nothing playing. */
        default JSONObject nowPlaying() { return null; }
        /** Band music page button: 1 play, 2 pause, 3 previous, 4 next, 5 volume up, 6 volume down. */
        default void musicButton(int button) { }
        /** User profile for calories / stress; null = not filled in. */
        default DeviceInit.Profile profile() { return null; }
        /** State changed ("scanning", "auth", "ready", "lost", "authfail", "off"). */
        default void onState(String state) { }
        /** A sync round finished and stored new data. */
        default void onData(int newSamples) { }
        /** Stress calibration progress: state "measuring" (left, beats) / "done" (score) / "fail". */
        default void onCalibration(String state, int a, int b) { }

        /**
         * 心跳直播（0x19 逐拍流）：测量期间每个包刷新一次，结束后 running=false
         * （endReason 说明是到点 / 被停 / 没数据 / 出错）。
         */
        default void onHrLive(HrLiveSession.Snapshot snapshot) { }

        /** ★0.1.22 手环按了「找手机」（0x0b/0x01）：true = 手机该响铃 + 震动，false = 停。 */
        default void onFindPhone(boolean start) { }

        /** ★0.1.22 读完的手环闹钟列表（0x08/0x03 应答；一条都没有 = 空表）。 */
        default void onAlarms(List<Alarms.EventAlarm> alarms) { }
    }

    /** ★0.1.22 要在 worker 线程里用当前 RequestRunner 跑的一小块活（读闹钟等要等回包的）。 */
    private interface RunnerJob { void run(RequestRunner rr) throws Exception; }

    public static final int PHASE_IDLE = 0, PHASE_SCAN = 1, PHASE_AUTH = 2, PHASE_READY = 3;

    private static final String PAIR_SP = "bandbridge_pair";
    private static final int[] DICT_CLASSES = { DictSync.EMOTION };   // HRV 500044 / skin temp 400012: not on Band 10

    private final Context app;
    private final Hooks hooks;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final LinkedBlockingQueue<Boolean> kick = new LinkedBlockingQueue<>();
    /* ★0.1.22 外部（UI / MCP）交来的小活：在同步循环开头、worker 线程里用 rr 跑 */
    private final LinkedBlockingQueue<RunnerJob> jobs = new LinkedBlockingQueue<>();

    private volatile boolean want = false;
    private volatile int phase = PHASE_IDLE;
    private volatile int gen = 0;
    private volatile String lastErr = "", lastStage = "";
    /* ★0.1.17【认证失败：重试 + 把原因交出来】——
       她 2026-12-17 的日志：Band 10 连上、服务发现 OK、通知订阅 OK ⇒ ready，然后就没了：
       phase 停在 2（PHASE_AUTH）。① 认证失败后 phase 留在 PHASE_AUTH ⇒ 界面永远显示
       「认证中」，看不到任何原因 ✗ ② 失败后既不重试也不收尾 ⇒ 只能她手动断开 ✗
       ⇒ 失败先自动重试 AUTH_MAX_RETRY 次（重新扫 / 自动连），还不行就把 phase 收回
         PHASE_IDLE + lastErr（界面 / 通知都会显示原因） */
    private int authFails = 0;
    private static final int AUTH_MAX_RETRY = 2;
    private volatile HuaweiLink link;
    private volatile AuthFlow auth;
    private volatile PacketAssembler assembler;
    private volatile RequestRunner runner;
    private volatile DeviceInit deviceInit;
    private volatile Thread worker;

    private final SampleStore samples;
    private final TruSleepStore truSleep;
    private final DictStore stress, emotion;

    /* per-connection flags */
    private volatile boolean profileDirty, autoStressSent, featWanted, featDone, wxWanted, wxAckOnly, dictKick, wantCalib, calibRunning;
    private volatile int featTries, round;
    private volatile long lastTruAt, lastStressAt, lastDictAt, wxSentAt, lastDataAt;
    private volatile String lastMusicSig = "";

    /* ── 手机 → 手环 通知（0x02/0x01）：★0.1.19 ─────────────────────────────────
       bandcore 里 Notifications.java 早就搬进来了（Gadgetbridge 的报文类），一直没接。
       做法跟 GB 一样：
         · 连上后问一次 NotificationCapabilities(0x02/0x05) + NotificationConstraints(0x02/0x02)
           —— 约束里 contentLength(0x02) 是「正文最多多少字」
         · 发 NotificationStateRequest(0x02/0x04, true) 告诉手环「通知打开」
         · pushNotification() ⇒ NotificationActionRequest(0x02/0x01)：
             msgId(0x01) + 类型(0x02, 0x7F=通用) + 0x03=true + 文本表(0x84/0x8C/0x8D:
             标题 0x03 / 发信人 0x02 / 正文 0x01) + 来源包名(0x11)
       ⚠️ 约束解析失败（有的型号少 tag，GB issue #5278）⇒ 用默认 300 字，不影响连手环 */
    private volatile boolean notifAsked = false;
    private volatile int notifMaxChars = 300;
    private final java.util.concurrent.atomic.AtomicInteger notifMsgId = new java.util.concurrent.atomic.AtomicInteger(0);

    /* 心跳直播（0x19 逐拍流）：请求 → 同步循环里跑一轮 → 结果留在 hrLiveSnap（结束后也留着） */
    private volatile int wantHrLiveSec;
    private volatile HrLiveSession hrLiveSess;
    private volatile HrLiveSession.Callback hrLiveCallback;
    private volatile HrLiveSession.Snapshot hrLiveSnap;

    public BandSession(Context context, Hooks hooks) {
        this.app = context.getApplicationContext();
        this.hooks = hooks == null ? new Hooks() { } : hooks;
        this.samples = new SampleStore(app);
        this.truSleep = new TruSleepStore(app);
        this.stress = new DictStore(app, "stress");
        this.emotion = new DictStore(app, DictSync.EMOTION);
    }

    /* ── public API ─────────────────────────────────────────────────────────── */

    public SampleStore samples() { return samples; }
    public TruSleepStore truSleep() { return truSleep; }
    public DictStore stress() { return stress; }
    public DictStore emotion() { return emotion; }
    public int phase() { return phase; }
    public boolean isReady() { return phase == PHASE_READY; }
    /* System Bluetooth bond (see HuaweiLink.sysBond). Manual, user-initiated only. */
    public int sysBondState() { HuaweiLink l = link; return l == null ? -1 : l.sysBondState(); }
    public String sysBond() { HuaweiLink l = link; return (l == null || !isReady()) ? "notready" : l.sysBond(); }
    public String sysUnbond() { HuaweiLink l = link; return l == null ? "nolink" : l.sysUnbond(); }
    public String lastError() { return lastErr; }
    /** 手环给的「通知正文最多多少字」（没问到就是默认 300）。 */
    public int notifMaxChars() { return notifMaxChars; }
    public String stage() { return lastStage; }
    public long lastDataAt() { return lastDataAt; }
    public int battery() { DeviceInit d = deviceInit; return d == null ? -1 : d.battery; }
    public String model() { DeviceInit d = deviceInit; return d == null ? "" : d.model; }
    public HuaweiStressParser.StressData calibration() { return StressSync.loadCalib(app); }
    public boolean calibrating() { return calibRunning; }

    /** Start (or retry). Needs BLUETOOTH_SCAN / BLUETOOTH_CONNECT already granted. */
    public void start() {
        want = true;
        lastErr = "";
        authFails = 0;
        h.post(() -> {
            if (phase == PHASE_READY && link != null) return;
            Thread w = worker;
            if (w != null && w.isAlive()) return;
            if (link != null && (link.hasGivenUp() || phase == PHASE_AUTH)) teardown();
            boot();
        });
    }

    public void stop() {
        want = false;
        authFails = 0;
        h.post(() -> { h.removeCallbacks(giveupRetry); teardown(); state("off"); });
    }

    /** Pull now (otherwise it pulls once a minute). */
    public void syncNow() {
        // TruSleep is a file download (a few seconds); tapping sync again within 2 min reuses the last one
        if (System.currentTimeMillis() - lastTruAt > 120_000L) lastTruAt = 0;
        kick.offer(Boolean.TRUE);
    }

    /** New weather is available from {@link Hooks#weather()} → push it now. */
    public void weatherChanged() { wxSentAt = 0; kick.offer(Boolean.TRUE); }

    /** Profile changed → resend on the next round. */
    public void profileChanged() { profileDirty = true; kick.offer(Boolean.TRUE); }

    /** Phone playback changed → tell the band (deduplicated). */
    public void nowPlayingChanged() { sendMusicInfo(false); }

    /** Start a 60-second stress calibration (sit still). Progress via {@link Hooks#onCalibration}. */
    public boolean calibrateStress() {
        if (phase != PHASE_READY || calibRunning) return false;
        wantCalib = true;
        kick.offer(Boolean.TRUE);
        return true;
    }

    /* ── 心跳直播：逐拍 RRI 流（service 0x19） ─────────────────────────────── */

    /**
     * 开始一次「心跳直播」：开手环的逐拍测量，把心跳一拍一拍换算成心率。
     * <b>立刻返回</b>；进度和结果通过 {@link Hooks#onHrLive(HrLiveSession.Snapshot)}。
     *
     * <p>跟压力校准一样，测量期间占用同步循环（那几十秒不拉分钟数据），结束后恢复。
     * 一次是有限窗口：默认 60 秒，最长 3 分钟（<b>能不能开到 3 分钟未验证</b>）。
     * 手环 0x19 的推送节奏也没真机量过，所以 {@code snapshot().lagMs} 就是判断
     * 「这是此刻还是几秒前」的依据。</p>
     *
     * @param seconds 5..180，越界会被夹住
     * @return false = 还没连上手环 / 已经在测
     */
    public boolean hrLiveStart(int seconds) { return hrLiveStart(seconds, null); }

    /**
     * 同上，但把进度回调给你（{@link HrLiveSession.Callback} 给的是
     * bpm / bpmAvg / beats / lagMs / lastBeatMsAgo 五个数），方便别的壳薄薄一层转出去。
     */
    public boolean hrLiveStart(int seconds, HrLiveSession.Callback callback) {
        if (phase != PHASE_READY) return false;
        if (hrLiveSess != null || wantHrLiveSec > 0) return false;
        int secs = Math.max(HrLiveSession.MIN_SECONDS, Math.min(HrLiveSession.MAX_SECONDS, seconds));
        hrLiveCallback = callback;
        hrLiveSnap = HrLiveSession.Snapshot.starting(System.currentTimeMillis(), secs);
        wantHrLiveSec = secs;
        kick.offer(Boolean.TRUE);
        return true;
    }

    /** 中途停掉心跳直播（不等它退；下一个轮询点就会收尾）。 */
    public void hrLiveStop() {
        HrLiveSession s = hrLiveSess;
        if (s != null) { s.stop(); return; }
        wantHrLiveSec = 0;                                      // 还没轮到它开：撤掉这次请求
        if (hrLiveSnap != null && hrLiveSnap.running) hrLiveSnap = null;   // 别留一个假的「正在测」
    }

    /** 在测（或已请求、还没开始）吗。 */
    public boolean hrLiveRunning() { return hrLiveSess != null || wantHrLiveSec > 0; }

    /** 当前 / 最近一次心跳直播的快照；从来没测过 = null（结束后也保留最后一次）。 */
    public HrLiveSession.Snapshot hrLiveSnapshot() { return hrLiveSnap; }

    /** Forget the paired identity (next start pairs as a new device). */
    public void forget() {
        try { app.getSharedPreferences(PAIR_SP, Context.MODE_PRIVATE).edit().clear().apply(); } catch (Throwable ignored) { }
        try { app.getSharedPreferences(io.github.bandbridge.core.auth.AuthState.PREF_FILE, Context.MODE_PRIVATE).edit().clear().apply(); } catch (Throwable ignored) { }
        io.github.bandbridge.core.transport.HuaweiLink.forgetAddr(app);   // also forget the saved band address (autoConnect target)
    }

    /* ── lifecycle ──────────────────────────────────────────────────────────── */

    private void state(String s) { try { hooks.onState(s); } catch (Throwable ignored) { } }

    private void boot() {
        if (!want || link != null) return;
        phase = PHASE_SCAN;
        lastStage = "scan";
        link = new HuaweiLink(app, new HuaweiLink.Listener() {
            @Override public void onReady() { lastStage = "link.ready"; phase = PHASE_AUTH; state("auth"); startAuth(); }
            @Override public void onPacket(byte[] data) { PacketAssembler as = assembler; if (as != null) as.feed(data); }
            @Override public void onLost(String why) {
                lastStage = "link.lost:" + why;
                lastErr = why;
                gen++;
                Thread w = worker;
                if (w != null) { try { w.interrupt(); } catch (Throwable ignored) { } }
                assembler = null; runner = null; auth = null;
                if ("giveup".equals(why)) {
                    phase = PHASE_IDLE;
                    h.removeCallbacks(giveupRetry);
                    h.postDelayed(giveupRetry, 5 * 60 * 1000L);   // band out of range: try again every 5 min
                } else if (phase != PHASE_IDLE) phase = PHASE_SCAN;
                state("lost");
            }
        });
        link.start();
        state("scanning");
    }

    private final Runnable giveupRetry = () -> {
        if (!want) return;
        HuaweiLink l = link;
        if (l != null && !l.hasGivenUp()) return;
        teardown();
        want = true;
        boot();
    };

    private void teardown() {
        gen++;
        phase = PHASE_IDLE;
        auth = null; assembler = null; runner = null;
        if (link != null) { link.stop(); link = null; }
        Thread w = worker;
        worker = null;
        if (w != null) { try { w.interrupt(); } catch (Throwable ignored) { } }
    }

    private boolean isPaired() { try { return app.getSharedPreferences(PAIR_SP, Context.MODE_PRIVATE).getBoolean("paired", false); } catch (Throwable t) { return false; } }
    private void markPaired() { try { app.getSharedPreferences(PAIR_SP, Context.MODE_PRIVATE).edit().putBoolean("paired", true).apply(); } catch (Throwable ignored) { } }

    /** 认证失败（主线程调用）：先重试 AUTH_MAX_RETRY 次，还不行就回到 IDLE + lastErr。 */
    private void onAuthFailed(String why) {
        lastErr = why;
        try { Probe.post("hwauth", "fail | " + why); } catch (Throwable ignored) { }
        authFails++;
        if (authFails <= AUTH_MAX_RETRY) {
            try { Probe.post("hwauth", "retry " + authFails + "/" + AUTH_MAX_RETRY); } catch (Throwable ignored) { }
            h.postDelayed(() -> {
                if (!want) return;
                teardown();
                want = true;
                boot();
            }, 2500L * authFails);
            return;
        }
        authFails = 0;
        teardown();
        state("authfail");
    }

    private void startAuth() {
        if (!want || link == null) return;
        final String addr = link.getAddr();
        final int myGen = ++gen;
        Thread old = worker;
        if (old != null && old.isAlive()) { try { old.interrupt(); } catch (Throwable ignored) { } }
        worker = new Thread(() -> {
            try {
                AuthFlow a = new AuthFlow(packet -> { HuaweiLink l = link; if (l != null) l.send(packet); }, app);
                a.setDeviceAddress(addr);
                a.setFirstConnection(!isPaired());
                assembler = new PacketAssembler(a.getParamsProvider(), new PacketAssembler.Sink() {
                    @Override public boolean onPacket(HuaweiPacket p) {
                        AuthFlow cur = auth;
                        if (cur != null && cur.isRunning()) { cur.onPacket(p); return true; }
                        RequestRunner r = runner;
                        return r != null && r.offer(p);
                    }
                    @Override public void onAsync(HuaweiPacket p) { onBandAsks(p, a); }
                });
                auth = a;
                boolean ok = a.run();
                if (myGen != gen) return;
                if (!ok) {
                    final String why = a.getLastError();
                    h.post(() -> { if (myGen == gen) onAuthFailed(why); });
                    return;
                }
                authFails = 0;
                markPaired();
                phase = PHASE_READY;
                Probe.post("hwauth", "ok | " + a.getAuthPath());

                RequestRunner rr = new RequestRunner(a.getParamsProvider(), slice -> { HuaweiLink l = link; if (l != null) l.send(slice); });
                runner = rr;
                DeviceInit init = new DeviceInit(rr);
                init.run();
                if (myGen != gen) return;
                deviceInit = init;
                state("ready");
                syncLoop(rr, myGen);
            } catch (Throwable t) {
                if (myGen != gen) return;
                final String why = t.getClass().getSimpleName() + ":" + t.getMessage();
                h.post(() -> { if (myGen == gen) onAuthFailed(why); });
            }
        }, "bandbridge-worker");
        worker.start();
    }

    /* ── what the band asks the phone (BLE callback thread: answer quickly, never block) ── */

    private void onBandAsks(HuaweiPacket p, AuthFlow a) {
        try {
            int svc = p.serviceId & 0xFF, cmd = p.commandId & 0xFF;
            if (svc == 0x01 && cmd == (DeviceConfig.PhoneInfo.id & 0xFF) && p instanceof DeviceConfig.PhoneInfo.Response) {
                DeviceConfig.PhoneInfo.Response r = (DeviceConfig.PhoneInfo.Response) p;
                r.parseTlv();
                HuaweiLink l = link;
                if (!r.isAck && l != null && r.info != null)
                    for (byte[] s : new DeviceConfig.PhoneInfo.Request(a.getParamsProvider(), r.info).serialize()) l.send(s);
            } else if (svc == 0x32 && cmd == 0x02) {                       // 生理期「改时间」：GB 回一个错误码 0x249F1（我们不管生理期）
                HuaweiPacket r = new HuaweiPacket(a.getParamsProvider());
                r.serviceId = 0x32; r.commandId = 0x02;
                r.setTlv(new HuaweiTLV().put(0x7f, 0x249F1));
                r.complete = true;
                HuaweiLink l = link;
                if (l != null) for (byte[] s : r.serialize()) l.send(s);
                Probe.post("hwasync", "menstrual modifyTime | answered");
            } else if (svc == 0x37 && cmd == 0x04) {                       // "new emotion data available"
                dictKick = true; kick.offer(Boolean.TRUE);
            } else if (p instanceof DataSync.ConfigCommand.Response) {     // featureManager asks for the feature list
                DataSync.ConfigCommand.Response cr = (DataSync.ConfigCommand.Response) p;
                cr.parseTlv();
                if ("featureManager".equals(cr.srcPackage) && !featDone) { featWanted = true; kick.offer(Boolean.TRUE); }
            } else if (svc == 0x01 && cmd == 0x38) {                     // 权限检查：GB 只回 permission==1（短信）→ status 0
                if (p instanceof DeviceConfig.PermissionCheck.PermissionCheckRequest) {
                    DeviceConfig.PermissionCheck.PermissionCheckRequest rq = (DeviceConfig.PermissionCheck.PermissionCheckRequest) p;
                    rq.parseTlv();
                    Probe.post("hwasync", "permcheck perm=" + rq.permission);
                    if (rq.permission == 1) {
                        HuaweiPacket r = new DeviceConfig.PermissionCheck.PermissionCheckResponse(
                                a.getParamsProvider(), rq.permission, (short) 0);
                        HuaweiLink l = link;
                        if (l != null) for (byte[] sb : r.serialize()) l.send(sb);
                        Probe.post("hwasync", "permcheck -> status 0 sent");
                    }
                }
            } else if (svc == 0x0f && cmd == 0x04) {                       // weather
                boolean wants = p.getTlv() != null && p.getTlv().getAsInteger(0x7f, -1) == 0x000186AA;
                if (wants) { if (System.currentTimeMillis() - wxSentAt > 20000L) { wxWanted = true; kick.offer(Boolean.TRUE); } }
                else { wxAckOnly = true; kick.offer(Boolean.TRUE); }
            } else if (svc == 0x25) {                                      // music page
                onMusicPacket(p);
            } else if (svc == FindPhone.id && cmd == FindPhone.Response.id) {   // ★0.1.22 手环上的「找手机」（不加密）
                if (p instanceof FindPhone.Response) {
                    FindPhone.Response fp = (FindPhone.Response) p;
                    fp.parseTlv();
                    Probe.post("hwfindphone", fp.start ? "band asks: start" : "band asks: stop");
                    try { hooks.onFindPhone(fp.start); } catch (Throwable ignored) { }
                    if (!fp.start) sendFindPhoneStop();   // GB：手环说停 ⇒ 手机回 StopRequest 让手环也收手
                } else {
                    noteUnhandled(svc, cmd, p);
                }
            } else {
                noteUnhandled(svc, cmd, p);
            }
        } catch (Throwable t) { Probe.post("hwasync", "fail | " + t.getClass().getSimpleName() + ":" + t.getMessage()); }
    }

    private int lastUnhandledKey = -1;
    private long lastUnhandledAt = 0;
    private int unhandledRepeats = 0;

    /**
     * 手环主动发来、我们还不会回的包：记进探针（同一种 10 秒内只记一次，带上重复次数）。
     * 不同型号会问不同的东西（比如 Band 7 按侧边键弹引导页时手环可能在等手机回某条命令），
     * 有了这行才知道下一步该回什么。只记服务号 / 命令号和前 24 字节 TLV，不记别的。
     */
    private void noteUnhandled(int svc, int cmd, HuaweiPacket p) {
        int key = (svc << 8) | cmd;
        long now = System.currentTimeMillis();
        if (key == lastUnhandledKey && now - lastUnhandledAt < 10000L) { unhandledRepeats++; return; }
        String more = unhandledRepeats > 0 && lastUnhandledKey >= 0
                ? " (上一种又来了 " + unhandledRepeats + " 次)" : "";
        lastUnhandledKey = key; lastUnhandledAt = now; unhandledRepeats = 0;
        String tlv = "";
        try {
            if (p.getTlv() != null) {
                byte[] b = p.getTlv().serialize();
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < b.length && i < 24; i++) sb.append(String.format("%02x", b[i]));
                tlv = " tlv=" + sb;
            }
        } catch (Throwable ignored) { }
        Probe.post("hwasync", String.format("unhandled svc=0x%02x cmd=0x%02x%s%s", svc, cmd, tlv, more));
    }

    private void sendPkt(HuaweiPacket pk) { try { RequestRunner r = runner; if (r != null && phase == PHASE_READY) r.sendOnly(pk); } catch (Throwable ignored) { } }

    /* ── 手机 → 手环 通知（0x02）── 连上后在 worker 线程跑一次 ─────────────────── */

    private void notifHandshake(RequestRunner rr) {
        HuaweiPacket.ParamsProvider pp = rr.params();
        try {
            HuaweiPacket caps = rr.call(new Notifications.NotificationCapabilities.Request(pp), 3000L, "notifCaps");
            caps.parseTlv();
            int c = (caps instanceof Notifications.NotificationCapabilities.Response)
                    ? (((Notifications.NotificationCapabilities.Response) caps).capabilities & 0xff) : -1;
            Probe.post("hwnotif", "caps=" + c);
        } catch (Throwable t) {
            Probe.post("hwnotif", "caps fail | " + t.getClass().getSimpleName() + ":" + t.getMessage());
        }
        try {
            HuaweiPacket con = rr.call(new Notifications.NotificationConstraints.Request(pp), 3000L, "notifCons");
            con.parseTlv();
            if (con instanceof Notifications.NotificationConstraints.Response) {
                java.nio.ByteBuffer b = ((Notifications.NotificationConstraints.Response) con).constraints;
                if (b != null && b.capacity() > Notifications.NotificationConstraintsType.contentLength + 1) {
                    int len = b.getShort(Notifications.NotificationConstraintsType.contentLength) & 0xffff;
                    int fmt = b.getShort(Notifications.NotificationConstraintsType.contentFormat) & 0xffff;
                    if (len > 20 && len < 4000) notifMaxChars = len;
                    Probe.post("hwnotif", "constraints | len=" + len + " fmt=" + fmt + " -> max=" + notifMaxChars);
                }
            }
        } catch (Throwable t) {
            Probe.post("hwnotif", "constraints fail | " + t.getClass().getSimpleName() + ":" + t.getMessage());
        }
        /* ★3.697 先把手环的勿扰计划清掉（GB 每次 init 都做，我们之前没做）*/
        clearDnd();
        try {
            rr.sendOnly(new Notifications.NotificationStateRequest(pp, true));
            Probe.post("hwnotif", "state on sent");
        } catch (Throwable t) { Probe.post("hwnotif", "state fail | " + t.getMessage()); }
        /* 0.1.20 WearMessagePushRequest(0x02/0x08)：手环「消息推送」开关（GB 初始化里也发）*/
        try {
            rr.sendOnly(new Notifications.WearMessagePushRequest(pp, false));
            Probe.post("hwnotif", "wearpush sent");
        } catch (Throwable t) { Probe.post("hwnotif", "wearpush fail | " + t.getMessage()); }
        /* 0.1.20 通知相关扩展位：73 replyActions / 74 startCall / 77 timestamp / 89 reply / 94 repeated / 120 removeSingle */
        try {
            DeviceInit di = deviceInit;
            if (di != null && di.expand != null) {
                Probe.post("hwnotif", "bits:73=" + xbit(di.expand, 73) + " 74=" + xbit(di.expand, 74)
                        + " 77=" + xbit(di.expand, 77) + " 89=" + xbit(di.expand, 89) + " 94=" + xbit(di.expand, 94)
                        + " 120=" + xbit(di.expand, 120));
            }
        } catch (Throwable ignored) { }
    }

    /**
     * 手机收到一条通知 ⇒ 推到手环（0x02/0x01）。
     * 0.1.20 补齐 Gadgetbridge 必塞的字段（Band 10 扩展位 77/89/94/120 都是 true）：
     *   0x19 notificationKey / 0x1a notificationId / 0x1b channelId、0x15 时间戳、0x18 replyKey、0x32 when。
     * 缺了这些手环回 0x7f=100000「成功」但不显示。
     */
    public boolean pushNotification(String title, String sender, String text, String sourceAppId) {
        return pushNotification(title, sender, text, sourceAppId,
                Notifications.NotificationType.generic, "", "", "", 0, 0L);
    }

    public boolean pushNotification(String title, String sender, String text, String sourceAppId, byte type,
                                    String category, String channelId, String notificationKey, int notificationId, long when) {
        try {
            RequestRunner r = runner;
            if (r == null || phase != PHASE_READY) return false;
            int max = notifMaxChars;
            String t = Notifications.cut(title, Math.min(max, 64));
            String s = Notifications.cut(sender, Math.min(max, 64));
            int bodyMax = Math.max(20, max - 13);                  /* GB: contentLength - 0xD */
            String b = Notifications.cut(text, bodyMax);
            if (t.isEmpty() && b.isEmpty()) return false;
            ArrayList<Notifications.NotificationActionRequest.TextElement> content = new ArrayList<>();
            content.add(new Notifications.NotificationActionRequest.TextElement(
                    (byte) Notifications.TextType.title, (byte) 2, t));
            content.add(new Notifications.NotificationActionRequest.TextElement(
                    (byte) Notifications.TextType.sender, (byte) 2, s));
            content.add(new Notifications.NotificationActionRequest.TextElement(
                    (byte) Notifications.TextType.text, (byte) 2, b));
            int id = notifMsgId.incrementAndGet();
            if (id > 255) { notifMsgId.set(1); id = 1; }

            byte[] ex = null;
            DeviceInit di = deviceInit;
            if (di != null) ex = di.expand;
            Notifications.NotificationActionRequest.AdditionalParams ap =
                    new Notifications.NotificationActionRequest.AdditionalParams();
            ap.supportsReply = xbit(ex, 89);
            ap.supportsReplyActions = xbit(ex, 73);
            ap.supportsTimestamp = xbit(ex, 77);
            ap.supportsRepeatedNotify = xbit(ex, 94);
            ap.supportsRemoveSingle = xbit(ex, 120);
            ap.replyKey = "";
            ap.notificationKey = notificationKey == null ? "" : notificationKey;
            ap.notificationId = notificationId;
            ap.channelId = channelId == null ? "" : channelId;
            ap.category = category == null ? "" : category;
            ap.address = "";
            ap.when = when;

            Notifications.NotificationActionRequest pk = new Notifications.NotificationActionRequest(
                    r.params(), (short) id, type, content, sourceAppId, ap);
            r.sendOnly(pk);
            Probe.post("hwnotif", "sent id=" + id + " len=" + b.length() + " nid=" + notificationId
                    + " ch=" + ap.channelId + " cat=" + ap.category
                    + (sourceAppId == null ? "" : " app=" + sourceAppId));
            return true;
        } catch (Throwable e) {
            Probe.post("hwnotif", "send fail | " + e.getClass().getSimpleName() + ":" + e.getMessage());
            return false;
        }
    }

    /**
     * ★3.697 关掉手环上的「勿扰 / 睡眠」计划 —— 照 Gadgetbridge 的初始化做法：
     *   GB 每次连上都会发 DndDeleteRequest(0x01/0x0B) + DndAddRequest(0x01/0x0C, dndEnable=false)。
     * 我们之前从来没发过 ⇒ 手环里还留着华为运动健康设的勿扰计划 ⇒ 通知「收下了（回成功）但不出声不亮屏」
     *   —— 正好对上 3.692~3.696 的现象（四种类型都不亮、手环每次都回 186a0 成功）。
     * start=00:00 / end=23:59 / cycle=0x7F（周一到周日都勾）都是 GB 的默认值。
     */
    public boolean clearDnd() {
        RequestRunner r = runner;
        if (r == null || phase != PHASE_READY) return false;
        try {
            r.sendOnly(new DeviceConfig.DndDeleteRequest(r.params()));
            Probe.post("hwnotif", "dnd delete sent");
        } catch (Throwable t) { Probe.post("hwnotif", "dnd delete fail | " + t.getMessage()); }
        try {
            r.sendOnly(new DeviceConfig.DndAddRequest(r.params(), false,
                    new byte[]{0x00, 0x00}, new byte[]{23, 59}, 0x7F, 0, false));
            Probe.post("hwnotif", "dnd add(off) sent");
        } catch (Throwable t) { Probe.post("hwnotif", "dnd add fail | " + t.getMessage()); }
        return true;
    }

    /* ── ★0.1.22 找手机 / 闹钟 / 久坐提醒 / 步数目标 / 高低温心率提醒（清单 T7–T10）── */

    /** 手机这边停铃了（手环再按一下 / 30 秒到 / 用户点了停）⇒ 告诉手环停（0x0b/0x02，TLV 0x01=2）。 */
    public boolean sendFindPhoneStop() {
        RequestRunner r = runner;
        if (r == null || phase != PHASE_READY) return false;
        try {
            r.sendOnly(new FindPhone.StopRequest(r.params()));
            Probe.post("hwfindphone", "stop sent");
            return true;
        } catch (Throwable t) {
            Probe.post("hwfindphone", "stop fail | " + t.getMessage());
            return false;
        }
    }

    /** 读手环上的事件闹钟列表（0x08/0x03）；结果通过 {@link Hooks#onAlarms(List)} 回来。 */
    public boolean requestAlarms() {
        if (phase != PHASE_READY) return false;
        jobs.offer(rr -> {
            HuaweiPacket p = rr.call(new Alarms.EventAlarmsList.Request(rr.params()), 4000L, "alarms");
            p.parseTlv();
            List<Alarms.EventAlarm> list = (p instanceof Alarms.EventAlarmsList.Response)
                    ? ((Alarms.EventAlarmsList.Response) p).eventAlarms : null;
            Probe.post("hwalarm", "list | n=" + (list == null ? -1 : list.size()));
            List<Alarms.EventAlarm> out = list == null ? new ArrayList<Alarms.EventAlarm>() : list;
            try { hooks.onAlarms(out); } catch (Throwable ignored) { }
        });
        kick.offer(Boolean.TRUE);
        return true;
    }

    /** 写回整张事件闹钟列表（0x08/0x01；index 从 1 开始；空表 = 全部关掉）。发完只看手环反应。 */
    public boolean saveAlarms(List<Alarms.EventAlarm> alarms) {
        if (phase != PHASE_READY) return false;
        final List<Alarms.EventAlarm> copy = new ArrayList<>();
        if (alarms != null) copy.addAll(alarms);
        jobs.offer(rr -> {
            Alarms.EventAlarmsRequest req = new Alarms.EventAlarmsRequest(rr.params());
            for (Alarms.EventAlarm a : copy) req.addEventAlarm(a);
            try {
                rr.call(req, 4000L, "setAlarms");
                Probe.post("hwalarm", "save ok | n=" + copy.size());
            } catch (Throwable t) {
                Probe.post("hwalarm", "save sent (no ack) | n=" + copy.size() + " | " + t.getMessage());
            }
        });
        kick.offer(Boolean.TRUE);
        return true;
    }

    /** ★0.1.22 T11（一半）：手机上清掉一条通知 ⇒ 告诉手环把那条也收掉（0x02/0x06 NotificationRemoveAction）。 */
    public boolean removeNotification(byte msgType, String sourceAppId, String notificationKey,
                                      int notificationId, String channelId, String category) {
        if (phase != PHASE_READY) return false;
        final byte type = msgType;
        final String appId = sourceAppId == null ? "" : sourceAppId;
        final String key = notificationKey == null ? "" : notificationKey;
        final int id = notificationId;
        final String ch = channelId == null ? "" : channelId;
        final String cat = category == null ? "" : category;
        jobs.offer(rr -> {
            rr.sendOnly(new Notifications.NotificationRemoveAction(rr.params(), type, appId, key, id, ch, cat));
            Probe.post("hwnotif", "remove sent id=" + id + " app=" + appId + " ch=" + ch);
        });
        kick.offer(Boolean.TRUE);
        return true;
    }

    /**
     * 久坐提醒（0x07/0x07）：on 开关 / intervalMin 间隔分钟 / start & end 各 {时, 分} /
     * cycle 星期掩码（1 一 2 二 4 三 8 四 16 五 32 六 64 日；照 Gadgetbridge AlarmUtils）。
     * ⚠️ 手环的当前状态读不到 ⇒ 发完只看手环反应。
     */
    public boolean setActivityReminder(boolean on, int intervalMin, int startHour, int startMin,
                                       int endHour, int endMin, int cycle) {
        if (phase != PHASE_READY) return false;
        final byte[] start = { (byte) startHour, (byte) startMin };
        final byte[] end = { (byte) endHour, (byte) endMin };
        final byte iv = (byte) intervalMin, cyc = (byte) cycle;
        jobs.offer(rr -> {
            rr.sendOnly(new FitnessData.ActivityReminder.Request(rr.params(), on, iv, start, end, cyc));
            Probe.post("hwfitness", "activityReminder on=" + on + " interval=" + intervalMin + " cycle=" + (cycle & 0xff));
        });
        kick.offer(Boolean.TRUE);
        return true;
    }

    /** 步数目标（0x07/0x01 MotionGoal）：跟 Gadgetbridge SendFitnessGoalRequest 一样 goalType=1 frameType=0、只填步数。 */
    public boolean setStepGoal(int steps) {
        if (phase != PHASE_READY) return false;
        final int goal = Math.max(1000, Math.min(100000, steps));
        jobs.offer(rr -> {
            rr.sendOnly(new FitnessData.MotionGoal.Request(rr.params(), (byte) 0x01, (byte) 0x00, goal, 0, (short) 0));
            Probe.post("hwfitness", "stepGoal " + goal);
        });
        kick.offer(Boolean.TRUE);
        return true;
    }

    /**
     * ★0.1.24 高心率提醒：改发 0x07/0x13（或 0x21 扩展）心率区间/警告配置 —— 照 Gadgetbridge
     *   HeartRateZoneConfigPacket。0.1.22/0.1.23 发的 0x07/0x1d HighHeartRateAlert 用户反馈「没反应」
     *   （GB 也没用过 0x1d；GB 初始化时真正发的是 0x13/0x21，0x08 开关 + 0x09 阈值）。
     *   年龄用资料里的生日算（算不出来用 30 岁，探针里写明 default）；阈值夹在 60..219。
     */
    public boolean setHighHrAlert(boolean enabled, int bpm) {
        if (phase != PHASE_READY) return false;
        final int th = Math.max(60, Math.min(219, bpm));
        jobs.offer(rr -> {
            int age = 30;
            boolean ageDefault = true;
            try {
                DeviceInit.Profile pf = hooks.profile();
                if (pf != null && pf.year > 1900) {
                    java.util.Calendar c = java.util.Calendar.getInstance();
                    age = c.get(java.util.Calendar.YEAR) - pf.year;
                    if (c.get(java.util.Calendar.MONTH) + 1 < pf.month
                            || (c.get(java.util.Calendar.MONTH) + 1 == pf.month && c.get(java.util.Calendar.DAY_OF_MONTH) < pf.day)) age--;
                    if (age > 0 && age < 130) ageDefault = false;
                    else age = 30;
                }
            } catch (Throwable ignored) { }
            DeviceInit di = deviceInit;
            boolean ext = di != null && di.supports(FitnessData.id, FitnessData.HeartRateZoneConfigPacket.id_extended);
            boolean simple = di != null && di.supports(FitnessData.id, FitnessData.HeartRateZoneConfigPacket.id_simple);
            if (ext || simple) {
                byte cmd = ext ? FitnessData.HeartRateZoneConfigPacket.id_extended : FitnessData.HeartRateZoneConfigPacket.id_simple;
                rr.sendOnly(new FitnessData.HeartRateZoneConfigPacket.Request(rr.params(), cmd, enabled, th, age));
                Probe.post("hwfitness", "highHrAlert zoneCfg cmd=0x" + Integer.toHexString(cmd & 0xff)
                        + " enabled=" + enabled + " limit=" + th + " age=" + age + (ageDefault ? "(default)" : ""));
            } else {
                /* 老/别的型号既没有 0x13 也没有 0x21：退回旧类（没验证过，至少探针能看出来）*/
                rr.sendOnly(new FitnessData.HighHeartRateAlert.Request(rr.params(), enabled, (byte) (th & 0xff)));
                Probe.post("hwfitness", "highHrAlert old 0x1d (no 0x13/0x21) enabled=" + enabled + " limit=" + th);
            }
        });
        kick.offer(Boolean.TRUE);
        return true;
    }

    /** 低心率提醒（0x07/0x22；isEncrypted=true）：开关 + 阈值 bpm。 */
    public boolean setLowHrAlert(boolean enabled, int bpm) {
        if (phase != PHASE_READY) return false;
        final int th = Math.max(30, Math.min(120, bpm));
        jobs.offer(rr -> {
            rr.sendOnly(new FitnessData.LowHeartRateAlert.Request(rr.params(), enabled, (byte) (th & 0xff)));
            Probe.post("hwfitness", "lowHrAlert enabled=" + enabled + " bpm=" + th);
        });
        kick.offer(Boolean.TRUE);
        return true;
    }

    private void sendMusicInfo(boolean force) {
        try {
            RequestRunner r = runner;
            if (r == null || phase != PHASE_READY) return;
            JSONObject np = hooks.nowPlaying();
            String title = np == null ? "" : np.optString("title", "");
            String artist = np == null ? "" : np.optString("artist", "");
            boolean playing = np != null && np.optBoolean("playing", false);
            String sig = title + "|" + artist + "|" + playing + "|" + (np != null);
            if (!force && sig.equals(lastMusicSig)) return;
            lastMusicSig = sig;
            android.media.AudioManager am = (android.media.AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            byte maxV = (byte) am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            byte curV = (byte) am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
            byte st = (byte) (np == null ? 0 : playing ? 3 : 2);
            r.sendOnly(new MusicControl.MusicInfo.Request(r.params(), artist, title, st, maxV, curV));
        } catch (Throwable t) { Probe.post("hwmusic", "info fail | " + t.getMessage()); }
    }

    private void onMusicPacket(HuaweiPacket p) throws Exception {
        RequestRunner r = runner;
        if (r == null) return;
        if (p instanceof MusicControl.MusicStatusResponse) {
            sendPkt(new MusicControl.MusicStatusRequest(r.params(), MusicControl.MusicStatusResponse.id, MusicControl.successValue));
            sendMusicInfo(true);
        } else if (p instanceof MusicControl.Control.Response) {
            MusicControl.Control.Response c = (MusicControl.Control.Response) p;
            c.parseTlv();
            if (!c.buttonPresent && !c.volumePresent) return;      // 100 = left the music page
            int raw = c.rawButton & 0xff;
            if (raw >= 1 && raw <= 6) hooks.musicButton(raw);
            if (c.volumePresent) {
                android.media.AudioManager am = (android.media.AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                if (c.volume >= 0 && c.volume <= am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC))
                    am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, c.volume, 0);
            }
            sendPkt(new MusicControl.MusicStatusRequest(r.params(), MusicControl.Control.id, MusicControl.successValue));
            h.postDelayed(() -> sendMusicInfo(true), 400);
        }
    }

    private static boolean xbit(byte[] caps, int which) {
        if (caps == null || which >= caps.length * 8) return false;
        int bit = 1 << (which % 8);
        return (caps[which / 8] & bit) == bit;
    }

    /* ── sync loop (worker thread) ──────────────────────────────────────────── */

    private void syncLoop(RequestRunner rr, int myGen) throws InterruptedException {
        kick.clear();
        profileDirty = true; autoStressSent = false; featDone = false; featTries = 0; wxSentAt = 0; lastMusicSig = "";
        notifAsked = false; notifMaxChars = 300; notifMsgId.set(0);   /* ★0.1.19 手环通知：一条连接只握手一次 */
        final Set<Integer> dictSkip = Collections.synchronizedSet(new HashSet<>());
        while (myGen == gen && phase == PHASE_READY) {
            /* ⓪-a ★0.1.22 外部交来的小活（读闹钟、写设置等）：只在 worker 线程里用 rr 跑 */
            RunnerJob job;
            while ((job = jobs.poll()) != null) {
                try { job.run(rr); }
                catch (Throwable t) { Probe.post("hwasync", "job fail | " + t.getClass().getSimpleName() + ":" + t.getMessage()); }
                if (myGen != gen) return;
            }
            /* ⓪ 心跳直播（0x19 逐拍流）：她 / MCP 要了一次就这里跑。
               测量期间占用 worker 和 runner（跟压力校准一样，那一轮不拉分钟数据），跑完恢复。 */
            if (wantHrLiveSec > 0 && hrLiveSess == null) {
                final int secs = wantHrLiveSec;
                wantHrLiveSec = 0;
                runHrLive(rr, secs);
                if (myGen != gen) return;
            }

            long now = System.currentTimeMillis() / 1000L;

            if (profileDirty) {
                DeviceInit.Profile pf = null;
                try { pf = hooks.profile(); } catch (Throwable ignored) { }
                if (pf != null) new DeviceInit(rr).sendProfile(pf);
                profileDirty = false;
            }

            /* ⓪-b 手环通知（0x02）：连接后问一次能力/约束 + 告诉手环「通知开」（★0.1.19） */
            if (!notifAsked) { notifAsked = true; notifHandshake(rr); if (myGen != gen) return; }

            /* ① heart rate / SpO2 / steps / resting HR — one record per minute on the band */
            long last = samples.lastTs();
            long from = last > 0 ? Math.max(last - 600, now - 10 * 86400L) : now - 3 * 86400L;
            List<StepSync.Sample> got = new StepSync(rr).quiet((round % 15) != 0).run((int) from, (int) now);
            if (myGen != gen) return;
            int added = samples.merge(got);
            if (added > 0) lastDataAt = System.currentTimeMillis();

            /* ② TruSleep (file download over 0x2C), every 30 min */
            DeviceInit di = deviceInit;
            if (di != null && System.currentTimeMillis() - lastTruAt > 30 * 60000L) {
                long lw = truSleep.lastWakeSec();
                long tFrom = lw > 0 ? Math.max(lw - 12 * 3600, now - 10 * 86400L) : now - 3 * 86400L;
                List<JSONObject> nights;
                if (xbit(di.expand, 143)) {
                    nights = new TruSleepSync(rr).run((int) tFrom, (int) now, di.expand);
                } else {
                    /* 老款手环（Band 7 等）没有字典式科学睡眠（扩展能力第 143 位）⇒ 走 GB 一直会拉的基础睡眠
                       0x07/0x0C → 0x07/0x0D（浅睡 / 深睡段），拼成一晚一晚，形状跟 TruSleep 一样 */
                    List<LegacySleepNights.Seg> segs = new ArrayList<>();
                    for (SleepSync.Seg g : new SleepSync(rr).run((int) tFrom, (int) now))
                        segs.add(new LegacySleepNights.Seg(g.start, g.end, g.type));
                    try { nights = LegacySleepNights.build(segs); }
                    catch (Throwable t) { nights = new ArrayList<>(); Probe.post("hwsleep", "build fail | " + t); }
                    Probe.post("hwsleep", "nights | " + nights.size());
                }
                if (myGen != gen) return;
                truSleep.merge(nights);
                lastTruAt = System.currentTimeMillis();
            }

            /* ③ feature list (the band keeps asking featureManager for it) */
            if (featWanted && !featDone && featTries < 2) {
                featWanted = false; featTries++;
                featDone = new FeatureUpload(rr).run("CN");
                if (myGen != gen) return;
            }

            /* ④ weather */
            if (wxAckOnly) { wxAckOnly = false; new WeatherSync(rr, false, false).ackDevice(); }
            if (wxWanted || System.currentTimeMillis() - wxSentAt > 60 * 60000L) {
                wxWanted = false;
                JSONObject wx = null;
                try { wx = hooks.weather(); } catch (Throwable ignored) { }
                if (wx != null) {
                    WeatherSync ws = new WeatherSync(rr, di != null && xbit(di.expand, 0x2f), di != null && xbit(di.expand, 0xc0));
                    if (ws.send(wx)) wxSentAt = System.currentTimeMillis();
                } else {
                    wxSentAt = System.currentTimeMillis() - 55 * 60000L;   // look again in 5 min
                    try { hooks.weatherNeeded(); } catch (Throwable ignored) { }
                }
                if (myGen != gen) return;
            }

            /* ⑤ stress: calibration on request, auto-stress on every connect, download every 30 min */
            StressSync ssy = new StressSync(rr, app);
            if (wantCalib) {
                wantCalib = false;
                calibRunning = true;
                try {
                    hooks.onCalibration("measuring", 60, 0);
                    HuaweiStressParser.StressData cd = ssy.calibrate((left, beats) -> hooks.onCalibration("measuring", left, beats));
                    if (cd != null) { autoStressSent = true; hooks.onCalibration("done", cd.score & 0xff, cd.level & 0xff); }
                    else hooks.onCalibration("fail", 0, 0);
                } finally { calibRunning = false; }
                if (myGen != gen) return;
            }
            if (!autoStressSent) { ssy.enableAuto(null); autoStressSent = true; }
            if (StressSync.loadCalib(app) != null && System.currentTimeMillis() - lastStressAt > 30 * 60000L) {
                long lm = stress.lastMs() / 1000L;
                long sFrom = lm > 0 ? Math.max(lm - 3600, now - 10 * 86400L) : now - 3 * 86400L;
                List<JSONObject> sr = ssy.download((int) sFrom, (int) now);
                if (myGen != gen) return;
                stress.merge(sr);
                lastStressAt = System.currentTimeMillis();
            }

            /* ⑥ emotion (P2P data dictionary): when the band says there is new data, or every 10 min */
            if (dictKick || System.currentTimeMillis() - lastDictAt > 10 * 60000L) {
                dictKick = false;
                DictSync ds = new DictSync(rr);
                for (int cls : DICT_CLASSES) {
                    if (dictSkip.contains(cls)) continue;
                    long lm = emotion.lastMs();
                    long dFrom = lm > 0 ? Math.max(lm + 1000, System.currentTimeMillis() - 10 * 86400000L) : System.currentTimeMillis() - 7 * 86400000L;
                    List<JSONObject> recs = ds.fetch(cls, dFrom);
                    if (myGen != gen) return;
                    if (ds.lastFailed) dictSkip.add(cls);
                    emotion.merge(recs);
                }
                lastDictAt = System.currentTimeMillis();
            }

            try { hooks.onData(added); } catch (Throwable ignored) { }
            round++;
            kick.poll(1, TimeUnit.MINUTES);                         // 手环约每分钟记一格（心跳直播是另开的 0x19 窗口，不算在内）
        }
    }

    /* ── 心跳直播（worker 线程内；把 0x19 逐拍流当心率用） ─────────────────── */

    /**
     * 跑一次心跳直播。这里的顺序很重要：
     * 先 {@code start()}（HrLiveSession 自己起线程），再 {@code awaitFinished()} —— 
     * 测量期间这个 worker 只等着，不碰 {@link RequestRunner}，所以 runner 的所有权是清楚的。
     */
    private void runHrLive(RequestRunner rr, int seconds) {
        final HrLiveSession.Callback user = hrLiveCallback;
        hrLiveCallback = null;
        final HrLiveSession sess = new HrLiveSession(rr);
        hrLiveSess = sess;
        HrLiveSession.Callback relay = new HrLiveSession.Callback() {
            @Override public void onUpdate(int bpm, int bpmAvg, int beats, long lagMs, long lastBeatMsAgo) {
                HrLiveSession.Snapshot snap = sess.snapshot();
                if (snap != null) emitHrLive(snap);
                if (user != null) {
                    try { user.onUpdate(bpm, bpmAvg, beats, lagMs, lastBeatMsAgo); } catch (Throwable ignored) { }
                }
            }

            @Override public void onEnd(HrLiveSession.Snapshot snap) {
                emitHrLive(snap);
                if (user != null) { try { user.onEnd(snap); } catch (Throwable ignored) { } }
            }
        };
        try {
            sess.start(seconds, relay);
            long wait = seconds * 1000L + HrLiveSession.HOST_WAIT_MARGIN_MS;
            if (!sess.awaitFinished(wait)) {
                Probe.post("hwlive", "stuck | " + seconds + "s 还没结束，主动停");
                sess.stop();
                sess.awaitFinished(5000L);
            }
        } catch (Throwable t) {
            Probe.post("hwlive", "fail | " + t.getClass().getSimpleName() + ":" + t.getMessage());
        } finally {
            hrLiveSess = null;
        }
    }

    private void emitHrLive(HrLiveSession.Snapshot snap) {
        hrLiveSnap = snap;
        try { hooks.onHrLive(snap); } catch (Throwable ignored) { }
    }
}

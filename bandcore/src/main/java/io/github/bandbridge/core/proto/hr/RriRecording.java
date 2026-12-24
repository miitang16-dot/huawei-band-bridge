package io.github.bandbridge.core.proto.hr;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 一次「心跳直播」的完整记录：手环推来的每个样本原样留着（包括手环标为无效的），给导出用。
 *
 * <p>存成 JSON：{@code {start, end, planned, reason, packets:[[到达毫秒, rri, sqi, rri, sqi, …], …]}}。
 * 手环的包里没有每一拍的时间戳，所以这里只记「包到达手机的时间」，不编造每拍的时刻。</p>
 */
public final class RriRecording {

    public static final String CSV_HEADER = "date,time,start_epoch_ms,packet,packet_at_epoch_ms,rri_ms,sqi,valid\n";

    private final long startMs;
    private final int plannedSeconds;
    private final List<int[]> samples = new ArrayList<>();   // 每包 {rri, sqi, rri, sqi, …}
    private final List<Long> times = new ArrayList<>();

    public RriRecording(long startMs, int plannedSeconds) {
        this.startMs = startMs;
        this.plannedSeconds = plannedSeconds;
    }

    /** 收一个包。{@code rriSqi} = rri、sqi 交替，按到达顺序，不过滤。 */
    public void addPacket(long atMs, int[] rriSqi) {
        times.add(atMs);
        samples.add(rriSqi.clone());
    }

    public boolean isEmpty() { return samples.isEmpty(); }

    public JSONObject toJson(long endMs, String reason) throws JSONException {
        JSONArray packets = new JSONArray();
        for (int i = 0; i < samples.size(); i++) {
            JSONArray p = new JSONArray();
            p.put(times.get(i));
            for (int v : samples.get(i)) p.put(Integer.valueOf(v));
            packets.put(p);
        }
        JSONObject o = new JSONObject();
        o.put("start", Long.valueOf(startMs));
        o.put("end", Long.valueOf(endMs));
        o.put("planned", Integer.valueOf(plannedSeconds));
        o.put("reason", reason == null ? "" : reason);
        o.put("packets", packets);
        return o;
    }

    /** 把一次记录摊成 CSV 行（一个样本一行，不含表头）。valid=1 的才是可以拿来算的间隔。 */
    public static void appendCsv(StringBuilder sb, JSONObject rec) throws JSONException {
        long start = rec.getLong("start");
        JSONArray packets = rec.getJSONArray("packets");
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
        for (int i = 0; i < packets.length(); i++) {
            JSONArray p = packets.getJSONArray(i);
            long at = p.getLong(0);
            String head = day.format(new Date(at)) + ',' + time.format(new Date(at)) + ',' + start + ',' + (i + 1) + ',' + at + ',';
            for (int k = 1; k + 1 < p.length(); k += 2) {
                int rri = p.getInt(k), sqi = p.getInt(k + 1);
                sb.append(head).append(rri).append(',').append(sqi).append(',')
                        .append(RriBeats.isValid(rri, sqi) ? 1 : 0).append('\n');
            }
        }
    }
}

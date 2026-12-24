package io.github.bandbridge.core.proto.hr;

import io.github.bandbridge.core.testing.T;

import org.json.JSONObject;

/** 自测 {@link RriRecording}：样本一个不丢、存取一圈不变、CSV 标得出无效样本。 */
public final class RriRecordingSelfTest {

    private RriRecordingSelfTest() {}

    public static void run() throws Exception {
        T.group("RRI 记录与 CSV");
        RriRecording r = new RriRecording(1_800_000_000_000L, 60);
        T.eq("没收到包", true, r.isEmpty());
        r.addPacket(1_800_000_005_000L, new int[]{812, 100, 0, 0, 200, 90});
        r.addPacket(1_800_000_009_000L, new int[]{798, 200});
        T.eq("收到包", false, r.isEmpty());

        JSONObject back = new JSONObject(r.toJson(1_800_000_060_000L, "timeup").toString());
        T.eq("开始时间", 1_800_000_000_000L, back.getLong("start"));
        T.eq("结束原因", "timeup", back.getString("reason"));
        StringBuilder sb = new StringBuilder();
        RriRecording.appendCsv(sb, back);
        String[] rows = sb.toString().split("\n");
        T.eq("一个样本一行，无效的也在", 4, rows.length);
        T.eq("有效样本", true, rows[0].endsWith(",1800000000000,1,1800000005000,812,100,1"));
        T.eq("sqi=0 标为无效", true, rows[1].endsWith(",0,0,0"));
        T.eq("间隔太短标为无效", true, rows[2].endsWith(",200,90,0"));
        T.eq("第二包", true, rows[3].endsWith(",2,1800000009000,798,200,1"));
        T.eq("列数和表头一致", RriRecording.CSV_HEADER.split(",").length, rows[0].split(",").length);
    }
}

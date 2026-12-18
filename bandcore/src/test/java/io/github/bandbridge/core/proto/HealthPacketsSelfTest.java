package io.github.bandbridge.core.proto;

import io.github.bandbridge.core.proto.packets.Alarms;
import io.github.bandbridge.core.proto.packets.FindPhone;
import io.github.bandbridge.core.proto.packets.Notifications;
import io.github.bandbridge.core.testing.T;

import java.util.List;

/**
 * ★0.1.22 清单 T7–T11 的新报文：找手机（0x0b）、闹钟（0x08）、通知移除（0x02/0x06）。
 * 报文结构照 Gadgetbridge（FindPhone.java / Alarms.java / Notifications.java）。
 */
public final class HealthPacketsSelfTest {

    private HealthPacketsSelfTest() {}

    public static void run() throws Exception {
        groupFindPhone();
        groupAlarms();
        groupRemove();
        groupHrZoneConfig();
        groupDailyAlerts();
    }

    /** ★0.1.25 日常高/低心率提醒：0x07/0x1d + 0x07/0x22（最新 Gadgetbridge SetHeartRateHighAlert/LowAlert 同款） */
    private static void groupDailyAlerts() throws Exception {
        T.group("HighHeartRateAlert (0x07/0x1d) / LowHeartRateAlert (0x07/0x22)：日常心率提醒");
        HuaweiPacket.ParamsProvider pp = new HuaweiPacket.ParamsProvider();
        io.github.bandbridge.core.proto.packets.FitnessData.HighHeartRateAlert.Request hi =
                new io.github.bandbridge.core.proto.packets.FitnessData.HighHeartRateAlert.Request(pp, true, (byte) 120);
        T.eq("high svc 0x07", (byte) 0x07, hi.serviceId);
        T.eq("high cmd 0x1d", (byte) 0x1d, hi.commandId);
        T.eq("high 0x01 enabled=true", Boolean.TRUE, hi.getTlv().getBoolean(0x01));
        T.eq("high 0x02 threshold=120", 120, hi.getTlv().getAsInteger(0x02));
        T.yes("high isEncrypted", hi.isEncrypted);
        io.github.bandbridge.core.proto.packets.FitnessData.HighHeartRateAlert.Request off =
                new io.github.bandbridge.core.proto.packets.FitnessData.HighHeartRateAlert.Request(pp, false, (byte) 120);
        T.eq("high off 0x01=false", Boolean.FALSE, off.getTlv().getBoolean(0x01));
        T.no("high off omits 0x02", off.getTlv().contains(0x02));
        io.github.bandbridge.core.proto.packets.FitnessData.LowHeartRateAlert.Request lo =
                new io.github.bandbridge.core.proto.packets.FitnessData.LowHeartRateAlert.Request(pp, true, (byte) 50);
        T.eq("low cmd 0x22", (byte) 0x22, lo.commandId);
        T.eq("low 0x01 enabled=true", Boolean.TRUE, lo.getTlv().getBoolean(0x01));
        T.eq("low 0x02 threshold=50", 50, lo.getTlv().getAsInteger(0x02));
    }

    /** ★0.1.24 高心率提醒改用 Gadgetbridge 的 HeartRateZoneConfigPacket（0x07/0x13、0x07/0x21） */
    private static void groupHrZoneConfig() throws Exception {
        T.group("HeartRateZoneConfigPacket (0x07/0x13、0x07/0x21)：高心率警告开关 0x08 + 阈值 0x09");
        HuaweiPacket.ParamsProvider pp = new HuaweiPacket.ParamsProvider();
        io.github.bandbridge.core.proto.packets.FitnessData.HeartRateZoneConfigPacket.Request ext =
                new io.github.bandbridge.core.proto.packets.FitnessData.HeartRateZoneConfigPacket.Request(
                        pp, io.github.bandbridge.core.proto.packets.FitnessData.HeartRateZoneConfigPacket.id_extended,
                        true, 120, 17);
        T.eq("svc 0x07", (byte) 0x07, ext.serviceId);
        T.eq("cmd 0x21 extended", (byte) 0x21, ext.commandId);
        HuaweiTLV sub = ext.getTlv().getObject(0x81);
        T.eq("0x08 warningEnable = true", Boolean.TRUE, sub.getBoolean(0x08));
        T.eq("0x09 warningHrLimit = 120", 120, sub.getAsInteger(0x09));
        T.eq("0x07 maxHr = 203 (220-17)", 203, sub.getAsInteger(0x07));
        T.eq("0x0b maxHr = 203", 203, sub.getAsInteger(0x0b));
        T.eq("0x02 warmUp = 102", 102, sub.getAsInteger(0x02));
        T.eq("0x03 fatBurning = 122", 122, sub.getAsInteger(0x03));
        T.eq("0x04 aerobic = 142", 142, sub.getAsInteger(0x04));
        T.eq("0x05 anaerobic = 162", 162, sub.getAsInteger(0x05));
        T.eq("0x06 extreme = 183", 183, sub.getAsInteger(0x06));
        T.yes("extended carries 0x0d..0x11 HRR", sub.contains(0x0d) && sub.contains(0x11));
        T.eq("0x0a calculateMethod = 0", 0, sub.getAsInteger(0x0a));
        T.eq("0x0c restHr = 60", 60, sub.getAsInteger(0x0c));

        io.github.bandbridge.core.proto.packets.FitnessData.HeartRateZoneConfigPacket.Request sim =
                new io.github.bandbridge.core.proto.packets.FitnessData.HeartRateZoneConfigPacket.Request(
                        pp, io.github.bandbridge.core.proto.packets.FitnessData.HeartRateZoneConfigPacket.id_simple,
                        false, 130, 30);
        T.eq("cmd 0x13 simple", (byte) 0x13, sim.commandId);
        HuaweiTLV s2 = sim.getTlv().getObject(0x81);
        T.eq("simple 0x08 = false", Boolean.FALSE, s2.getBoolean(0x08));
        T.eq("simple 0x09 = 130", 130, s2.getAsInteger(0x09));
        T.eq("simple maxHr = 190 (220-30)", 190, s2.getAsInteger(0x07));
        T.no("simple has no HRR 0x0d", s2.contains(0x0d));
    }

    private static void groupFindPhone() throws Exception {
        T.group("FindPhone (0x0b)：找手机不加密 / StopRequest 0x01=2");

        HuaweiPacket.ParamsProvider pp = new HuaweiPacket.ParamsProvider();

        FindPhone.Response r = new FindPhone.Response(pp);
        T.eq("svc 0x0b", (byte) 0x0b, r.serviceId);
        T.eq("cmd 0x01", (byte) 0x01, r.commandId);
        T.no("isEncrypted = false", r.isEncrypted);
        r.setTlv(new HuaweiTLV().put(0x01, true));
        r.parseTlv();
        T.yes("start=true parsed", r.start);

        FindPhone.Response stopped = new FindPhone.Response(pp);
        stopped.setTlv(new HuaweiTLV().put(0x01, false));
        stopped.parseTlv();
        T.no("start=false parsed", stopped.start);

        FindPhone.Response missing = new FindPhone.Response(pp);
        missing.setTlv(new HuaweiTLV());
        missing.parseTlv();
        T.no("missing 0x01 defaults to false", missing.start);

        FindPhone.StopRequest stop = new FindPhone.StopRequest(pp);
        T.eq("StopRequest svc", (byte) 0x0b, stop.serviceId);
        T.eq("StopRequest cmd", (byte) 0x02, stop.commandId);
        T.eq("StopRequest 0x01 = 2", (byte) 2, stop.getTlv().getByte(0x01));
    }

    private static void groupAlarms() throws Exception {
        T.group("Alarms (0x08)：写闹钟 / 读列表应答");

        HuaweiPacket.ParamsProvider pp = new HuaweiPacket.ParamsProvider();
        pp.setTransactionsCrypted(false);

        Alarms.EventAlarmsRequest req = new Alarms.EventAlarmsRequest(pp);
        req.addEventAlarm(new Alarms.EventAlarm((byte) 1, true, (byte) 7, (byte) 30, (byte) 0x1F, "起床"));
        req.setEncryption(false);
        req.setSliced(false);
        List<byte[]> slices = req.serialize();
        T.yes("serialize returns slices", slices != null && !slices.isEmpty());
        T.eq("svc 0x08", (byte) 0x08, req.serviceId);
        T.eq("cmd 0x01", (byte) 0x01, req.commandId);
        HuaweiTLV alarm = req.getTlv().getObject(0x81).getObjects(0x82).get(0);
        T.eq("index 0x03 = 1", (byte) 1, alarm.getByte(0x03));
        T.eq("status 0x04 = true", Boolean.TRUE, alarm.getBoolean(0x04));
        T.eq("time 0x05 = 07:30", (short) ((7 << 8) | 30), alarm.getShort(0x05));
        T.eq("repeat 0x06 = 0x1F", (byte) 0x1F, alarm.getByte(0x06));
        T.eq("name 0x07", "起床", alarm.getString(0x07));

        /* 读列表应答：0x81{0x82{alarm}} */
        HuaweiTLV outer = new HuaweiTLV().put(0x81, new HuaweiTLV().put(0x82,
                new HuaweiTLV().put(0x03, (byte) 2).put(0x04, false)
                        .put(0x05, (short) ((22 << 8) | 15)).put(0x06, (byte) 0x7F).put(0x07, "睡午觉")));
        Alarms.EventAlarmsList.Response resp = new Alarms.EventAlarmsList.Response(pp);
        resp.setTlv(outer);
        resp.parseTlv();
        T.eq("list size", 1, resp.eventAlarms.size());
        Alarms.EventAlarm a = resp.eventAlarms.get(0);
        T.eq("parsed index", (byte) 2, a.index);
        T.no("parsed status false", a.status);
        T.eq("parsed hour", (byte) 22, a.startHour);
        T.eq("parsed minute", (byte) 15, a.startMinute);
        T.eq("parsed repeat", (byte) 0x7F, a.repeat);
        T.eq("parsed name", "睡午觉", a.name);
    }

    private static void groupRemove() throws Exception {
        T.group("NotificationRemoveAction (0x02/0x06)");

        HuaweiPacket.ParamsProvider pp = new HuaweiPacket.ParamsProvider();
        Notifications.NotificationRemoveAction rm = new Notifications.NotificationRemoveAction(
                pp, Notifications.NotificationType.generic, "com.tencent.mm",
                "0|com.tencent.mm|12345||0", 12345, "chat", "msg");
        T.eq("svc 0x02", (byte) 0x02, rm.serviceId);
        T.eq("cmd 0x06", (byte) 0x06, rm.commandId);
        HuaweiTLV tlv = rm.getTlv();
        T.eq("0x01 msgType = generic", (byte) 0x7F, tlv.getByte(0x01));
        T.eq("0x02 sourceAppId", "com.tencent.mm", tlv.getString(0x02));
        T.eq("0x03 notificationKey", "0|com.tencent.mm|12345||0", tlv.getString(0x03));
        T.eq("0x04 notificationId", 12345, tlv.getAsInteger(0x04));
        T.eq("0x05 channelId", "chat", tlv.getString(0x05));
        T.eq("0x06 category", "msg", tlv.getString(0x06));
    }
}

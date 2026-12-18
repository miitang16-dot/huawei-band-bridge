package io.github.bandbridge.core.proto;

import io.github.bandbridge.core.proto.packets.DeviceConfig;
import io.github.bandbridge.core.proto.packets.Notifications;
import io.github.bandbridge.core.testing.T;

import java.util.ArrayList;
import java.util.List;

/**
 * ★0.1.19 手机 → 手环通知（服务 0x02）：报文长什么样、手环的「约束」怎么读、文本怎么裁。
 *
 * 报文结构照着 Gadgetbridge 的 SendNotificationRequest：
 *   NotificationActionRequest(0x02/0x01) = 0x01 msgId + 0x02 类型(0x7F 通用) + 0x03 true
 *     + 0x84{ 0x8C{ 0x8D{ 0x0E 类型 / 0x0F 编码 / 0x10 文本 } … } } + 0x11 来源包名
 *   文本类型：0x03 标题 / 0x02 发信人 / 0x01 正文
 * 约束 NotificationConstraints(0x02/0x02) 的响应：0x81{0x82{0x90{ 0x91{ 0x12 类型号, 0x13 格式, 0x14 长度 }}}}，
 *   类型号 0x01 ⇒ 0x14 是「正文最多多少字节」（两字节大端）。
 */
public final class NotificationsSelfTest {

    private NotificationsSelfTest() {}

    public static void run() throws Exception {
        groupActionRequest();
        groupEmptyContent();
        groupConstraints();
        groupCut();
        groupAdditionalParams();
        groupDnd();
    }

    private static Notifications.NotificationActionRequest.TextElement el(int type, String text) {
        return new Notifications.NotificationActionRequest.TextElement((byte) type, (byte) 2, text);
    }

    private static void groupActionRequest() throws Exception {
        T.group("Notifications: NotificationActionRequest (0x02/0x01)");

        HuaweiPacket.ParamsProvider pp = new HuaweiPacket.ParamsProvider();
        pp.setTransactionsCrypted(false);
        ArrayList<Notifications.NotificationActionRequest.TextElement> content = new ArrayList<>();
        content.add(el(Notifications.TextType.title, "渊默"));
        content.add(el(Notifications.TextType.sender, ""));
        content.add(el(Notifications.TextType.text, "在吗"));

        Notifications.NotificationActionRequest p = new Notifications.NotificationActionRequest(
                pp, (short) 7, Notifications.NotificationType.generic, content, "com.tencent.mm", null);

        T.eq("serviceId = 0x02", Notifications.id, p.serviceId);
        T.eq("commandId = 0x01", Notifications.NotificationActionRequest.id, p.commandId);

        HuaweiTLV tlv = p.getTlv();
        T.eq("0x01 msgId", 7, tlv.getAsInteger(0x01));
        T.eq("0x02 notificationType = generic 0x7F", 0x7F, tlv.getAsInteger(0x02));
        T.eq("0x03 = true (vibrate)", 1, tlv.getAsInteger(0x03));
        T.eq("0x11 sourceAppId", "com.tencent.mm", tlv.getString(0x11));

        List<HuaweiTLV> items = tlv.getObject(0x84).getObject(0x8C).getObjects(0x8D);
        T.eq("text list has 3 elements", 3, items.size());
        T.eq("1st = title (0x0E=3)", (byte) 3, items.get(0).getByte(0x0E));
        T.eq("1st text 0x10", "渊默", items.get(0).getString(0x10));
        T.eq("encoding 0x0F = 2", (byte) 2, items.get(0).getByte(0x0F));
        T.eq("2nd = sender (0x0E=2)", (byte) 2, items.get(1).getByte(0x0E));
        T.no("empty element carries no 0x10", items.get(1).contains(0x10));
        T.eq("3rd = body (0x0E=1)", (byte) 1, items.get(2).getByte(0x0E));
        T.eq("3rd text 0x10", "在吗", items.get(2).getString(0x10));

        /* 真的能出帧：serialize() 至少返回 1 片，且首字节是 0x5A（加密在真机上由 link/params 负责，这里关掉）*/
        p.setEncryption(false);
        p.setSliced(false);
        List<byte[]> slices = p.serialize();
        T.yes("serialize() returns slices", slices != null && !slices.isEmpty());
        T.eq("first slice starts with the magic byte", (byte) 0x5A, slices.get(0)[0]);
    }

    private static void groupEmptyContent() {
        T.group("Notifications: empty text list ⇒ payloadEmpty (0x04)");

        HuaweiPacket.ParamsProvider pp = new HuaweiPacket.ParamsProvider();
        Notifications.NotificationActionRequest p = new Notifications.NotificationActionRequest(
                pp, (short) 8, Notifications.NotificationType.generic,
                new ArrayList<Notifications.NotificationActionRequest.TextElement>(), null, null);
        T.yes("0x04 (empty payload) is set", p.getTlv().contains(0x04));
        T.no("no 0x84 text container", p.getTlv().contains(0x84));
        T.no("no 0x11 sourceAppId", p.getTlv().contains(0x11));
    }

    private static void groupConstraints() throws Exception {
        T.group("Notifications: NotificationConstraints (0x02/0x02) 响应解析");

        HuaweiPacket.ParamsProvider pp = new HuaweiPacket.ParamsProvider();
        HuaweiTLV content = new HuaweiTLV().put(0x12, (byte) 0x01).put(0x13, (byte) 0x02)
                .put(0x14, new byte[]{0x01, 0x00});                              // 256
        HuaweiTLV sign = new HuaweiTLV().put(0x12, (byte) 0x06).put(0x13, (byte) 0x02)
                .put(0x14, new byte[]{0x00, 0x1E});                              // 30
        HuaweiTLV container = new HuaweiTLV().put(0x91, content).put(0x91, sign);
        HuaweiTLV outer = new HuaweiTLV().put(0x81,
                new HuaweiTLV().put(0x82, new HuaweiTLV().put(0x90, container)));

        Notifications.NotificationConstraints.Response r =
                new Notifications.NotificationConstraints.Response(pp);
        r.setTlv(outer);
        r.parseTlv();
        T.eq("contentFormat 0x00 = 2", (short) 2,
                r.constraints.getShort(Notifications.NotificationConstraintsType.contentFormat));
        T.eq("contentLength 0x02 = 256", (short) 256,
                r.constraints.getShort(Notifications.NotificationConstraintsType.contentLength));
        T.eq("contentSignSupport 0x0A = 1", (short) 1,
                r.constraints.getShort(Notifications.NotificationConstraintsType.contentSignSupport));

        /* 少 tag 的型号（GB issue #5278：Honor Choice Watch 2i 缺 0x12）⇒ 必须抛 ParseException
           —— BandSession.notifHandshake 里 catch 住退回默认 300，不影响连手环 */
        HuaweiTLV badSub = new HuaweiTLV().put(0x13, (byte) 0x02).put(0x14, new byte[]{0x00, 0x64});
        HuaweiTLV badOuter = new HuaweiTLV().put(0x81,
                new HuaweiTLV().put(0x82, new HuaweiTLV().put(0x90, new HuaweiTLV().put(0x91, badSub))));
        Notifications.NotificationConstraints.Response bad =
                new Notifications.NotificationConstraints.Response(pp);
        bad.setTlv(badOuter);
        T.thrown("missing 0x12 throws ParseException", HuaweiPacket.ParseException.class, bad::parseTlv);
    }

    private static void groupCut() {
        T.group("Notifications.cut — 文本裁剪");

        T.eq("null ⇒ 空串", "", Notifications.cut(null, 10));
        T.eq("换行/制表压成空格", "a b c", Notifications.cut("a\nb\tc", 10));
        T.eq("多个空格合一 + 去首尾空白", "a b", Notifications.cut("  a   b  ", 10));
        T.eq("不超长就原样", "在吗", Notifications.cut("在吗", 10));
        T.eq("超长 ⇒ 截到 max 并加省略号", "1234\u2026", Notifications.cut("1234567890", 5));
        T.eq("max<=1 ⇒ 不截", "1234567890", Notifications.cut("1234567890", 1));
    }

    /** 0.1.20：Gadgetbridge 必塞的附加字段（缺了手环回成功但不显示） */
    private static void groupAdditionalParams() throws Exception {
        T.group("Notifications: AdditionalParams（0x19 key / 0x1a id / 0x1b channel / 0x15 ts / 0x18 replyKey）");

        HuaweiPacket.ParamsProvider pp = new HuaweiPacket.ParamsProvider();
        Notifications.NotificationActionRequest.AdditionalParams ap =
                new Notifications.NotificationActionRequest.AdditionalParams();
        ap.supportsReply = true;          // 位 89
        ap.supportsTimestamp = true;      // 位 77
        ap.supportsRepeatedNotify = true; // 位 94
        ap.supportsRemoveSingle = true;   // 位 120
        ap.notificationKey = "0|com.tencent.mm|12345||0";
        ap.notificationId = 12345;
        ap.channelId = "chat";
        ap.category = "msg";
        ap.when = 1700000000000L;

        Notifications.NotificationActionRequest p = new Notifications.NotificationActionRequest(
                pp, (short) 9, Notifications.NotificationType.generic,
                new ArrayList<Notifications.NotificationActionRequest.TextElement>(), "com.tencent.mm", ap);
        HuaweiTLV tlv = p.getTlv();
        T.eq("0x19 notificationKey", "0|com.tencent.mm|12345||0", tlv.getString(0x19));
        T.eq("0x1a notificationId", 12345, tlv.getAsInteger(0x1a));
        T.eq("0x1b channelId", "chat", tlv.getString(0x1b));
        T.eq("0x12 category", "msg", tlv.getString(0x12));
        T.yes("0x15 timestamp present (seconds)", tlv.contains(0x15));
        T.yes("0x18 replyKey present (supportsReply)", tlv.contains(0x18));
        T.yes("0x32 when present", tlv.contains(0x32));

        /* 全部位都 false（老型号）⇒ 这些字段一个都不该有（GB 的行为） */
        Notifications.NotificationActionRequest.AdditionalParams none =
                new Notifications.NotificationActionRequest.AdditionalParams();
        none.notificationKey = "k"; none.notificationId = 1; none.channelId = "c";
        none.category = ""; none.replyKey = "";
        Notifications.NotificationActionRequest q = new Notifications.NotificationActionRequest(
                pp, (short) 10, Notifications.NotificationType.generic,
                new ArrayList<Notifications.NotificationActionRequest.TextElement>(), null, none);
        T.no("no 0x19 when repeatedNotify/removeSingle are false", q.getTlv().contains(0x19));
        T.no("no 0x15 when supportsTimestamp is false", q.getTlv().contains(0x15));
        T.no("no 0x18 when supportsReply is false", q.getTlv().contains(0x18));
        T.no("empty category is not written", q.getTlv().contains(0x12));
    }

    /** 0.1.21：关掉手环的勿扰计划（GB 每次初始化都发 DndDelete + DndAdd(enable=false)，我们之前没发） */
    private static void groupDnd() throws Exception {
        T.group("DND 清计划 (0x01/0x0B 删 / 0x01/0x0C 加 off)");

        HuaweiPacket.ParamsProvider pp = new HuaweiPacket.ParamsProvider();

        DeviceConfig.DndDeleteRequest del = new DeviceConfig.DndDeleteRequest(pp);
        T.eq("DndDelete svc", (byte) 0x01, del.serviceId);
        T.eq("DndDelete cmd", (byte) 0x0B, del.commandId);
        T.eq("DndDelete 0x81{0x02=1}", (byte) 0x01, del.getTlv().getObject(0x81).getByte(0x02));

        DeviceConfig.DndAddRequest add = new DeviceConfig.DndAddRequest(
                pp, false, new byte[]{0x00, 0x00}, new byte[]{23, 59}, 0x7F, 0, false);
        T.eq("DndAdd svc", (byte) 0x01, add.serviceId);
        T.eq("DndAdd cmd", (byte) 0x0C, add.commandId);
        HuaweiTLV inner = add.getTlv().getObject(0x81);
        T.eq("0x02 = 1", (byte) 0x01, inner.getByte(0x02));
        T.eq("0x03 dndEnable = false", (byte) 0x00, inner.getByte(0x03));
        T.eq("0x04 = 0", (byte) 0x00, inner.getByte(0x04));
        T.bytes("0x05 start 00:00", new byte[]{0x00, 0x00}, inner.getBytes(0x05));
        T.bytes("0x06 end 23:59", new byte[]{23, 59}, inner.getBytes(0x06));
        T.eq("0x07 cycle 0x7F", (byte) 0x7F, inner.getByte(0x07));
        T.no("0x08 不在（allowDndLiftWrist=false）", inner.contains(0x08));
    }
}

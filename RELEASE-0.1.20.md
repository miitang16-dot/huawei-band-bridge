# 手环桥 0.1.20 · 测试包（通知回执「成功」但手环不显示 → 补齐 Gadgetbridge 必塞的字段）

0.1.19 把「手机 → 手环通知」接上了：报文发出去，手环也回了 `0x7f = 0x000186a0`（100000 = 成功），
但手环上**不亮**。这一版对着 Gadgetbridge 的 `SendNotificationRequest` 逐字段比，补了漏掉的东西。
仍然是测试版，debug 签名。

| | |
|---|---|
| 版本 | `0.1.20`（versionCode 21） |
| 包名 | `io.github.bandbridge` |
| 文件 | [`dist/huawei-band-bridge-0.1.20-debug.apk`](dist/huawei-band-bridge-0.1.20-debug.apk) |
| 大小 | 338193 字节 |
| MD5 | `80db65541981008b76b136cfb337e210` |
| 签名 | Android **debug** 签名（与 0.1.0~0.1.19 相同，可覆盖安装） |
| 系统要求 | Android 8.0+（minSdk 26），`targetSdk 35`，`compileSdk 36` |

## 改了什么

- **通知包补齐 GB 必塞的附加字段**（Band 10 的扩展能力位 77 / 89 / 94 / 120 都是 true）：
  - `0x19 notificationKey`（`0|包名|id||0`，跟 GB 的 `getNotificationKey` 同口径）、`0x1a notificationId`、
    `0x1b channelId` —— 位 94 `repeatedNotify` / 位 120 `removeSingle`
  - `0x15` 时间戳（位 77 `addIconTimestamp`）
  - `0x18 replyKey`（位 89 `reply`）
  - `0x12 category`、`0x32 when`
  - 这些位为 false 的老型号 ⇒ 一个都不写（照 GB 的行为）。
- **回手环的权限检查**（`0x01/0x38` `PermissionCheck`）：手环在每条通知之后都会问，
  Gadgetbridge 的回应是 `permission == 1`（短信）才回 `PermissionCheckResponse(perm, 0)`，其余不理 —— 照做。
  （`hwasync | permcheck perm=N` 进诊断）
- **`WearMessagePushRequest`（`0x02/0x08`）**：Gadgetbridge 初始化时也发的「消息推送」开关。
- **诊断**：`hwnotif | sent id=… nid=… ch=… cat=… app=…`；`hwasync | permcheck perm=…`；
  以及所有「不认识的包」（`hwasync | unhandled svc=0x.. cmd=0x.. tlv=…`）—— 这次就是靠它看到手环的权限检查的。

## 证据等级

- `selftest.sh` **338/338** 通过（新增 11 项：`AdditionalParams` 的 0x19/0x1a/0x1b/0x12/0x15/0x18/0x32，
  以及「位为 false 就不写」）。
- `:app:assembleDebug` 通过。
- **仍未上真机**：这个包是不是就能亮了，得用户那边试。

## 用法

1. 装上 0.1.20（覆盖安装即可）；
2. 手环连上后发一条消息（或者设置页那行「手机通知」开关先确认在开）；
3. 还不亮：「复制诊断信息」里的 `hwnotif` / `hwasync` 那几行发回来。

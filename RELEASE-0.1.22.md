# 手环桥 0.1.22 · 健康页照「华为运动健康」补齐 + 手环找手机 / 闹钟 / 提醒（她 2026-12-18 清单）

她 2026-12-18：「开源项目的那个 app，还有我们的自用前端都要做」。
这一版把清单 T1–T10 在开源 App（原生 Java 健康页 + 主界面手环设置）和 bandcore 里都做了一遍，
T11 只做了「手机上清掉通知 → 手环收掉」，T12（运动记录）没做。

| | |
|---|---|
| 版本 | `0.1.22`（versionCode 23） |
| 包名 | `io.github.bandbridge` |
| 文件 | [`dist/huawei-band-bridge-0.1.22-debug.apk`](dist/huawei-band-bridge-0.1.22-debug.apk) |
| 大小 | 379473 字节 |
| MD5 | `c411783c84ae81a0054967d7b3545ec4` |
| SHA-256 | `bf6c2841d354bfe87d56637875ef2b789c4f70112747d84ed5cc1e2faab14c13` |
| 签名 | Android **debug** 签名（与 0.1.0~0.1.21 相同，可覆盖安装） |
| 系统要求 | Android 8.0+（minSdk 26），`targetSdk 35`，`compileSdk 36` |

## 健康页（T1–T6）

- **最近 10 天日期条**（今天 / 昨天 / 周X + 月/日）：健康页不再只看今天；过去日期只看那一天自己的记录，
  今天缺数据时保留原来的 36 小时回退。
- **T1 心率可滑动时间轴**：1 小时 / 3 小时 / 全天；横向拖动、松手吸附整点；按住（或点一下）出竖线 + 浮标
  （时间 + 心率），松手 2 秒消失；上方一行「这一小时 · 最高 / 最低 / 平均 / 静息」跟着窗口走；
  静息心率画淡虚线；>11 分钟没点断开。
- **T2 血氧**：同一个时间轴组件点模式 + 全程最低点小圈 + 窗口统计（最低/平均/最高/次数）。
- **T3 睡眠**：按真实时长画阶段时间轴（深/浅/REM/醒），一屏约 4.5 小时可滑；按住显示「时间 · 阶段」
  （有真实分钟心率时加「· 心率 N」）；入睡/醒来时间；下面 **最近 7 晚对比**（缺的写「没有记录」）。
- **T4 心率区间**：生日 → 年龄 → HRmax = 220 − 年龄；五档（静息<50% / 燃脂 50–60 / 有氧 60–70 /
  无氧 70–80 / 极限 80%+）；时长条 + 每档分钟/占比，点一档看「哪些小时多少分」；没填生日提示先填，不猜。
- **T5 步数**：目标进度条 + 近 7 天柱状（每天总数按分钟增量求和，带目标线）。目标读 `bandbridge` 的
  `step_goal`（默认 8,000；在主界面「手环设置」里改）。
- **T6 压力 / 情绪**：最近 7 / 30 天日均压力折线（没记录的天不画点不连线）+ 情绪三档天数占比条；
  点某一天切回那天的单日卡片（30 天也能点）。

## 手环设置（T7–T11，主界面新增「手环设置（发到手环）」）

- **T7 找手机**：bandcore 新增 `FindPhone`（0x0b，不加密）+ `onBandAsks` 接 `0x0b/0x01`；
  手机响系统默认来电铃声 + 波形震动，最长 30 秒自动停；手环再按一下（start=false）也停；
  停时发 `StopRequest`（0x0b/0x02，TLV 0x01=2）。清单加 `VIBRATE` 权限。探针 `hwfindphone`。
- **T8 闹钟**：bandcore 新增 `Alarms`（0x08；EventAlarmsRequest / EventAlarmsList / SmartAlarm 系列，照 Gadgetbridge）
  + `HuaweiPacket` 分发；主界面「读取闹钟」→ 列表 → 点一条开关 → 整张列表发回。探针 `hwalarm`。
- **T9 久坐提醒 + 步数目标**：`FitnessData.ActivityReminder`（0x07/0x07：开关 / 间隔 / 起止 HH:mm / 星期掩码）+
  `FitnessData.MotionGoal`（0x07/0x01）；主界面填好发出去，输入存本机；`step_goal` 健康页共用。
- **T10 高 / 低心率提醒**：`FitnessData.HighHeartRateAlert`（0x07/0x1d）/ `LowHeartRateAlert`（0x07/0x22），
  两条 `isEncrypted = true`；开关 + 阈值字节。手环当前状态读不到，界面写明只负责发。探针 `hwfitness`。
- **T11（一半）**：`MediaListener.onNotificationRemoved` → `NotifRelay.onRemoved` → `0x02/0x06 NotificationRemoveAction`
  （跟推送同一套过滤 / key 口径）。手环上回复（0x02/0x10 → RemoteInput）**没做**。
- **T12 运动记录**：按清单 P2，未做。
- 明确不做：卡路里、距离、表盘、OTA、女性健康。

## 改的文件

- `bandcore/proto/packets/FindPhone.java`（新）、`Alarms.java`（新）
- `bandcore/proto/HuaweiPacket.java`（0x08/0x03、0x08/0x04、0x0b/0x01 分发）
- `bandcore/BandSession.java`（worker 小活队列 `jobs`；Hooks `onFindPhone/onAlarms`；onBandAsks 接 0x0b/0x01；
  `sendFindPhoneStop / requestAlarms / saveAlarms / removeNotification / setActivityReminder / setStepGoal /
  setHighHrAlert / setLowHrAlert`）
- `app/HealthData.java`、`Charts.java`、`HealthActivity.java`、`MainActivity.java`、`BandService.java`
- `app/FindPhoneRinger.java`（新）、`NotifRelay.java`、`MediaListener.java`、`AndroidManifest.xml`
- `bandcore/src/test/.../HealthPacketsSelfTest.java`（新）、`tools/selftest/SelfTestRunner.java`

## 验证

- `:app:compileDebugJavaWithJavac` 通过；`:app:assembleDebug` 通过（14s）。
- `bash selftest.sh` **382/382** 通过（原 350 + 新增 32：FindPhone 响应/StopRequest、Alarms 写闹钟与列表解析、
  NotificationRemoveAction TLV）。
- **没上真机**：滑动时间轴/浮标手感、心率区间/趋势图排版、找手机响铃与震动、闹钟读/写、久坐/步数目标/心率提醒在
  手环上的实际反应、通知移除手环是否收掉 —— 都需要装包真机看；探针 `hwfindphone / hwalarm / hwfitness / hwnotif`。

# 手环桥 0.1.25 · 更正：高心率提醒（日常）用回 0x07/0x1d；0x07/0x21 是运动中心率上限

0.1.24 把高心率提醒改成了 `0x07/0x21` 心率区间/警告配置 —— **这是错的**。用户/她自己试了
「都没有响」，查了最新 Gadgetbridge（Codeberg master）和华为手环 10 的官方说明后确认：

- **日常「心率过高提醒」** 走 `0x07/0x1d HighHeartRateAlert`（`0x01` 开关 + `0x02` 阈值）
  和 `0x07/0x22 LowHeartRateAlert` —— 最新 Gadgetbridge 的
  `SetHeartRateHighAlert` / `SetHeartRateLowAlert` 就是原样发这两个类（我们 0.1.22 原来就是对的）。
- `0x07/0x21`（或 `0x13`）`HeartRateZoneConfigPacket` 是**运动心率区间 + 运动心率上限预警**，
  只在开启锻炼时检查；平时戴着不运动永远不会响。
- **手环只认的阈值档位**（华为运动健康里也是这几档）：
  - 高心率：100 / 110 / 120 / 130 / 140 / 150 bpm
  - 低心率：40 / 45 / 50 bpm
- **触发条件（华为手环 10 官方说明）**：日常提醒需在非活动 / 睡眠状态先待约 30 分钟，
  心率再**持续 10 分钟以上**高于（或低于）阈值才震动一次并弹提示 —— 不是一超过就响；
  检测到睡着时还不震动（醒来后才提醒）。我们连上时会发 `EnableAutomaticHeartrate`（0x07/0x17）打开自动心率测量，
  探针里 `autoHR on | ok 7f04000186a0` 已确认成功。

## 改了什么

- `BandSession.setHighHrAlert / setLowHrAlert` 改回 `FitnessData.HighHeartRateAlert`（0x1d）/
  `LowHeartRateAlert`（0x22）；阈值夹在 100–150 / 40–50；探针：
  `hwfitness | highHrAlert 0x1d enabled=true bpm=120 (日常心率过高提醒：非活动30分钟后持续10分钟超过才震)`。
- App 界面：阈值范围校验改 100–150 / 40–50，提示写清「日常提醒、要持续 10 分钟、30 分钟非活动」和
  「运动中的心率上限是另一条」。
- 保留 `HeartRateZoneConfigPacket` 类（注释改成运动上限配置），先不用。
- 自测：新增 HighHeartRateAlert / LowHeartRateAlert 报文检查，`bash selftest.sh` **411/411** 通过。

| | |
|---|---|
| 版本 | `0.1.25`（versionCode 26） |
| 文件 | [`dist/huawei-band-bridge-0.1.25-debug.apk`](dist/huawei-band-bridge-0.1.25-debug.apk) |
| 大小 | 381081 字节 |
| MD5 | `ca4965dc3e6997d8253186f34d1b5437` |
| SHA-256 | `d5a6586f3f82923385b2bd551fd631b5dc47235f88d394d37ca82e51d8e14c2f` |
| 签名 | Android **debug** 签名（与 0.1.0~0.1.24 相同，可覆盖安装） |

## 怎么验证（重要）

因为触发条件是「非活动 30 分钟 + 持续 10 分钟超过阈值」，**当场设完不会马上响**：
1. 阈值设 100（或更高档），打开高心率提醒，发到手环（探针出现 `highHrAlert 0x1d enabled=true bpm=100`）。
2. 安安静静坐着 30 分钟以上（别在运动/锻炼里），让心率真的持续 10 分钟 > 100，才会震一下弹「心率过高」。
3. 如果只是走路心率 105 但人处于活动状态，或者只超过几十秒，都可能不响 —— 这是手环自己的规则，不是没发到。

# 手环桥 0.1.24 · 修「高心率提醒没反应」：换 Gadgetbridge 真正在用的 0x07/0x21 心率警告配置

有用户反馈：0.1.22 加的「高心率提醒」打开/设了阈值，手环没反应。

## 原因

0.1.22 发的是 `FitnessData.HighHeartRateAlert`（`0x07/0x1d`）：
这个类从 bandcore 一开始就有，但**不是 Gadgetbridge 在用的命令**（Gadgetbridge 从来没有发过
`0x1d` / `0x22`）。手环命令表里虽然有 `0x07/0x1d`、`0x07/0x22`（Band 10 支持列表：
`7:1,3,7,9,a,e,13,16,17,18,1d,1e,21,22,23,24,25,28,29,6,1f`），但没人验证过它认不认这个 TLV。

Gadgetbridge 真正用来配手环心率警告的是 **`0x07/0x13`（简易）/ `0x07/0x21`（扩展）
`HeartRateZoneConfigPacket`**：

```
0x81 {
  0x08   心率警告开关 (true/false)
  0x09   警告阈值 (bpm)
  0x02   热身 50% 最大心率
  0x03   燃脂 60%
  0x04   有氧 70%
  0x05   无氧 80%
  0x06   极限 90%
  0x07   最大心率 (= 220 − 年龄)
  0x0b   最大心率
  —— 扩展 0x21 还带：
  0x0a   计算方式 (0 = MHR)
  0x0c   静息心率 (60)
  0x0d–0x11  HRR 五档阈值
}
```

## 改了什么

- `bandcore/proto/packets/FitnessData.java`：新增 `HeartRateZoneConfigPacket.Request`
  （照 Gadgetbridge `HeartRateZonesConfig` 的算法；默认加密）。
- `bandcore/BandSession.setHighHrAlert(enabled, bpm)`：改成发 `0x07/0x21`（手环支持扩展时；否则 `0x13`）；
  年龄用个人资料里的生日算（没有资料用 30 岁并在探针写明 `(default)`）；阈值夹在 60–219。
  老型号两个命令都没有时才退回旧 `0x1d`。
- 探针：`hwfitness | highHrAlert zoneCfg cmd=0x21 enabled=true limit=120 age=17`。
- 低心率提醒（0x07/0x22）**这次没动**，仍未验证；如果也没反应，下一版再看（Gadgetbridge 目前没有对应实现）。
- 自测新增 19 项，`bash selftest.sh` **401/401** 通过。

| | |
|---|---|
| 版本 | `0.1.24`（versionCode 25） |
| 文件 | [`dist/huawei-band-bridge-0.1.24-debug.apk`](dist/huawei-band-bridge-0.1.24-debug.apk) |
| 大小 | 381545 字节 |
| MD5 | `6ae32e14d8d692e311ea11c994c1aaa1` |
| SHA-256 | `0c393df896f5e7ed60998810da50cecf75799d35f5c4e2ffc27431cbfa52332b` |
| 签名 | Android **debug** 签名（与 0.1.0~0.1.23 相同，可覆盖安装） |

## 验证 / 待验证

- `:app:compileDebugJavaWithJavac`、`:app:assembleDebug` 通过；`selftest.sh` 401/401 全过。
- **仍需真机验证**：装 0.1.24 → 手环设置里把高心率阈值设低（比如 80–90，或先运动/紧张一下）→
  发送 → 看手环有没有提醒；再看「复制诊断信息」里 `hwfitness | highHrAlert zoneCfg ...` 是否出现。

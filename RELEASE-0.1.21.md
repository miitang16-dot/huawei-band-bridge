# 手环桥 0.1.21 · 测试包（通知「收到」但手环不亮 → 手环的勿扰计划没清）

0.1.19 / 0.1.20 把通知报文接上了、字段也补齐了：手环**每次都回 `186a0` 成功**，
可手环就是**不亮、不响**。这一版找到的那个「为什么」——

**Gadgetbridge 每次连上手环都会做的一件事，我们一直没做：删掉手环里的勿扰计划。**
`SendDndDeleteRequest`（`0x01/0x0B`）+ `SendDndAddRequest`（`0x01/0x0C`，`dndEnable=false`）。
我们只发「消息推送打开」，没发这两条 ⇒ 手环里如果还留着华为运动健康设的勿扰/睡眠计划，
通知**照样收、照样回成功，就是不出声不亮屏**（「勿扰」就是这个语义）。

仍然是测试版，debug 签名。

| | |
|---|---|
| 版本 | `0.1.21`（versionCode 22） |
| 包名 | `io.github.bandbridge` |
| 文件 | [`dist/huawei-band-bridge-0.1.21-debug.apk`](dist/huawei-band-bridge-0.1.21-debug.apk) |
| 大小 | 338461 字节 |
| MD5 | `0809874781de8e0e198e3d5af6aaafe1` |
| SHA-256 | `5e5e78995aea26b08c031b6e38cc84f3a3bbcb1d2f46c66642dce9d829940e90` |
| 签名 | Android **debug** 签名（与 0.1.0~0.1.20 相同，可覆盖安装） |
| 系统要求 | Android 8.0+（minSdk 26），`targetSdk 35`，`compileSdk 36` |

## 改了什么

- **连上后清掉手环的勿扰计划**：`BandSession.clearDnd()`，照 Gadgetbridge 的默认值
  （`DndDeleteRequest` 删干净 → `DndAddRequest(dndEnable=false, 00:00~23:59, 周一到周日)`）。
  在 `notifHandshake` 里（`0x02/0x04` 状态之前）调一次。
- 诊断：`hwnotif | dnd delete sent` / `dnd add(off) sent`。

## 证据等级

- `selftest.sh` **350/350** 通过（新增 12 项：DndDelete / DndAdd 的 TLV 结构）。
- `:app:assembleDebug` 通过。
- **仍未上真机**：清掉勿扰后通知会不会亮，要用户那边试。

## 若还是不行

「复制诊断信息」里的 `hwnotif` / `hwasync` 发回来；并顺手看一眼手环上：
**下拉快捷开关 / 设置 → 勿扰模式 是不是开着**（手动开的勿扰这两条命令也能关掉，但先确认一下）。

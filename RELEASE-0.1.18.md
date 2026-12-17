# 手环桥 0.1.18 · 测试包（手机放歌不显示歌名 —— 通知使用权开了之后不生效的 bug）

有用户反馈：从自己前端放歌时手环能显示歌名，但用手机上的音乐 App 放歌就不显示。这一版修的就是那个 bug。
仍然是测试版，debug 签名。

| | |
|---|---|
| 版本 | `0.1.18`（versionCode 19） |
| 包名 | `io.github.bandbridge` |
| 文件 | [`dist/huawei-band-bridge-0.1.18-debug.apk`](dist/huawei-band-bridge-0.1.18-debug.apk) |
| 大小 | 333317 字节 |
| MD5 | `7a04de793cd2e481c36a2e62168f80b9` |
| SHA-256 | `d719a1a53cd236055625e0e7469c2a59836c8677b37fa2734154cf2cb7cf9c9a` |
| 签名 | Android **debug** 签名（证书与 0.1.0~0.1.17 相同，可以覆盖安装） |
| 系统要求 | Android 8.0+（minSdk 26），`targetSdk 35`，`compileSdk 36` |

## 改了什么

- **通知使用权开启后，媒体会话不会再生效的 bug（根因）**
  `Media.start()` 只在 `BandService.onCreate` 里跑一次。如果那时还没给「通知使用权」，
  它直接 return，`MediaSessionManager` 永远是 null ⇒ **之后用户去把权限开了，也不会重新接上** ✗
  ⇒ 手环只能切歌，拿不到歌名。修：
  - `NotificationListenerService.onListenerConnected()`（= 权限刚给到）⇒ 让 BandService 重新接（`Media.recheck()`）
  - 回到 App 界面（`onResume`）也再 recheck 一次
  - 已经接过的（msm 非空）就只重新拉一次当前活动会话，不重复注册
  - `stop()` 会把 msm 清空，所以断开重连/权限被撤再给都能重新接上
- **`hwmusic` 探针进「复制诊断信息」**：现在诊断里有
  `hwmusic | start | ok sessions=N nowPlaying=…`、`hwmusic | pick | n=… cur=… hasAccess=…`、
  `hwmusic | np | title=yes/empty playing=…`、`hwmusic | start | no access`
  ⇒ 下次看不到歌名时，「复制诊断信息」就能看出是权限没给、还是手机那个 App 没有媒体会话。

## 证据等级

- `selftest.sh` 298/298 通过；`:app:assembleDebug` 编译通过。
- **未上真机**：权限页回来重新接、hwmusic 探针，还没在真机上看过。

## 用法

1. 装上 0.1.18；
2. 打开手环桥 → 设置里那行「手环音乐页」点「去开启」→ 给「通知使用权」（华为可能还要在「设备与应用通知」里打开手环桥）；
3. 回来直接放歌（不用重启）→ 看手环「音乐」页有没有歌名；
4. 还没有的话，「复制诊断信息」发回来，看 `hwmusic` 那几行。

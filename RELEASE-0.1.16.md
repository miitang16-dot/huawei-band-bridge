# 手环桥 0.1.16 · 测试包（定时自动导出）

有用户希望数据能自动同步到自己指定的地方，拿去自己分析。这一版加了**定时自动导出**。仍然是测试版，debug 签名。

| | |
|---|---|
| 版本 | `0.1.16`（versionCode 17） |
| 包名 | `io.github.bandbridge` |
| 文件 | [`dist/huawei-band-bridge-0.1.16-debug.apk`](dist/huawei-band-bridge-0.1.16-debug.apk)（下面附件里也有） |
| 大小 | 331829 字节 |
| MD5 | `A91BB87D7EF69113603E82E5F6651795` |
| SHA-256 | `6C0B44FDAB12B8B1D4CC8CB5AAF558938E675BE84F9FECAF8BC3E4943CAF5392` |
| 签名 | Android **debug** 签名（证书与 0.1.0~0.1.15 相同，可以覆盖安装） |
| 系统要求 | Android 8.0+（minSdk 26），`targetSdk 35`，`compileSdk 36` |

## 改了什么

主页新增「自动导出」卡片：

- **导到哪里**：
  - 手机里的文件夹：用系统的「选择文件夹」选一个目录，让坚果云、Syncthing 这类同步 App 盯着它就会自己同步走；
  - WebDAV：比如坚果云 `https://dav.jianguoyun.com/dav/`，账号是登录邮箱，密码用网页版「账户信息 › 安全选项 › 第三方应用管理」里生成的**应用密码**。只支持 https，密码只存在手机上。
- **多久导一次**：6 小时 / 12 小时 / 每天。另有「现在导出一次」「全部重写」。
- **导出的样子**（都在 `HuaweiBandBridge/` 里）：
  ```
  bandbridge-latest.json   全部存档原样打包，每次覆盖
  samples/2026-12-11.csv   每分钟数据，一天一个文件
  sleep/…  trusleep/…  stress/…  emotion/…
  ```
  每次只重写内容有变化的那几天。手机里每分钟数据只留 10 天，开着自动导出，老日子会一直留在你那边。

另外：手动导出时，睡眠分段（`hw_sleep`）以前被错当成心率表格，现在单独导出开始、结束、时长和类型。

## 证据等级

- GitHub Actions 编译和 `selftest` 通过；按天拆文件的逻辑用四种存档格式跑过。
- **还没在真机上看过**：选文件夹写入、坚果云上传、鸿蒙上定时任务多久真的被叫醒，欢迎反馈。

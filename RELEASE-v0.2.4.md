## v0.2.4 — 修复同步时 "cannot start a transaction within a transaction" 报错

v0.2.3 已能在坚果云上建立同步文件夹(感谢截图确认),但部分设备(实测 MatePad 11.5 / HarmonyOS 4.2)在把数据写进本机库时报 `cannot start a transaction within a transaction (Sqlite code 1 SQLITE_ERROR)`。本版本修复,**直接覆盖安装即可**。

### 根因与修复

- Android 的 SQLiteDatabase 事务按**调用线程**记账;应用的数据库调用跑在协程 IO 线程池上,不同事务落到同一池线程上交错时,老系统 SQLite 会拒绝开启新事务
- 新增 SerializedSql:所有数据库操作固定到一个专用线程上按序执行,从根上排掉事务交错;事务块内部的嵌套调用直接执行,不会排队自等
- UI 读写、后台同步、立即同步全部经此通道,行为与数据格式不变

### 验证

- 40 项单元测试全过,新增 2 项并发事务回归(8 线程 × 60 轮嵌套事务,模拟按线程记账的 SQLite)
- 同步格式、坚果云降级写入(v0.2.3)等既有修复不受影响

### 安装

下载 `RetainPDF-Android-v0.2.4.apk` 覆盖安装(Android 8.0+ / HarmonyOS 3–4,平板横屏)。签名一致,设置与数据保留;装好后点「立即同步」。

**Full Changelog**: https://github.com/ZF3373/retain-pdf-android/compare/v0.2.3...v0.2.4

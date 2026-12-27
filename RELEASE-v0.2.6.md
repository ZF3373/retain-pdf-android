## v0.2.6 — 根治同步事务报错:改用 SAVEPOINT,不再依赖系统框架的事务接口

v0.2.4/0.2.5 在部分设备(实测 MatePad 11.5 / HarmonyOS 4.2)同步时仍报 `cannot start a transaction within a transaction`。本次找到真正的根因并绕开,**直接覆盖安装即可**。

### 根因

- Android 框架的 `SQLiteDatabase.beginTransaction()` 在这台设备的系统实现上,只要连接上残留事务状态就直接抛错,且该状态跨线程共享——之前的单线程串行化(v0.2.4)治不了它
- 本版**完全不用框架的 begin/end 事务接口**:改为直接执行 `SAVEPOINT / RELEASE / ROLLBACK TO` SQL。SAVEPOINT 在事务内外都能开,天然免疫这个系统缺陷;嵌套事务由应用自己记深度,内层直接执行
- 外层失败只回滚到保存点,不碰别人的事务;外键/约束错误照旧转成友好类型

### 验证

- 42 项单元测试全过(与电脑版已发布版 v2026.12.26 Rust 引擎双向互通)
- 模拟器真机冒烟:造好的老库迁移后,经 WebDAV 完整跑通一轮同步(format 8 空文件夹自动降 7、设备注册、5 个实体 + 6 个文件包上传成功)

### 安装

下载 `RetainPDF-Android-v0.2.6.apk` 覆盖安装(签名一致,设置与数据保留),点「立即同步」。

**Full Changelog**: https://github.com/ZF3373/retain-pdf-android/compare/v0.2.5...v0.2.6

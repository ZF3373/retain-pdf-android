## v0.2.1 — 修复老系统(HarmonyOS / Android 12 及以下)覆盖安装后闪退

**v0.2.0 在 HarmonyOS 4.2(如 MatePad 11.5 BTKR-W00)、Android 12 及更老的设备上,从 v0.1.0 覆盖安装后打开会直接退出**;新装(无老数据)不受影响。本版本修复,**直接下载覆盖安装即可,数据无需清理**。

### 原因

老库升级用了 `ALTER TABLE … DROP COLUMN`,该语法需要 SQLite 3.35+(Android 13 起才自带);HarmonyOS 4.2 / Android 12 的系统 SQLite 是 3.32,执行时抛异常导致启动即崩溃。模拟器(API 35)测不出,已补老 SQLite 行为的回归测试。

### 修复

- jobs 表去掉旧列改为**整表重建**(老 SQLite 全兼容);不经过 RENAME 老表,十来张子表的外键仍正确指向 jobs,级联删除行为有测试覆盖
- 启动兜底:万一初始化再出错,显示错误详情页而不是闪退,并把堆栈写到应用数据目录 `data/init-error.txt`,方便反馈排查

### 验证

- 34 项单元测试全过(新增「老 SQLite 无 DROP COLUMN」迁移回归)
- 模拟器实测:v0.1.0 原始老库覆盖升级成功(书、任务状态、老收藏→笔记、术语表全保留);已升级过的 v0.2.0 库再装本版本无影响

### 安装

下载 `RetainPDF-Android-v0.2.1.apk` 覆盖安装(Android 8.0+ / HarmonyOS 3–4,平板横屏)。debug 签名与之前版本一致,可直接覆盖。

**Full Changelog**: https://github.com/ZF3373/retain-pdf-android/compare/v0.2.0...v0.2.1

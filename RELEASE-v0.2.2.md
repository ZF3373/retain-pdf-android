## v0.2.2 — 修复部分 HarmonyOS 设备缺少 JSON1 扩展导致的启动失败

v0.2.1 在部分设备(实测 MatePad 11.5 / HarmonyOS 4.2,系统 SQLite 未编译 JSON1 扩展)上启动报 `no such function: json_valid`。本版本修复,**直接覆盖安装即可**。

### 修复

- 启动时探测系统 SQLite 是否带 JSON1:有则保留 `item_references.extra_csl_json` 的 `json_valid` CHECK 约束(与电脑版一致);没有则去掉该约束建表(应用写入侧本就只存合法 JSON,数据与同步协议不受影响)
- 全库排查确认其余表结构与查询不依赖任何 SQLite 扩展函数

### 验证

- 35 项单元测试全过(新增「无 JSON1」建表+老库迁移回归)
- 该设备上如再遇启动问题,错误页会显示具体原因(感谢反馈截图,本次即据此定位)

### 安装

下载 `RetainPDF-Android-v0.2.2.apk` 覆盖安装(Android 8.0+ / HarmonyOS 3–4,平板横屏)。debug 签名与之前版本一致,可直接覆盖,数据保留。

**Full Changelog**: https://github.com/ZF3373/retain-pdf-android/compare/v0.2.1...v0.2.2

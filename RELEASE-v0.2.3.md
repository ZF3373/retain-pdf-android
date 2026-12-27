## v0.2.3 — 修复坚果云 WebDAV 同步失败(拒绝隐藏文件名)

v0.2.2 在坚果云 WebDAV 上首次同步报「WebDAV 上的上级目录不存在(MOVE …/.format.json.tmp-…)」。根因:坚果云不允许创建**点开头的隐藏文件名**,而原子写入的临时文件沿用了电脑版的 `.文件名.tmp-随机数` 命名,PUT/MOVE 被坚果云以 409 拒绝。本版本修复,**直接覆盖安装即可**。

### 修复

- WebDAV 原子写遇到 409 时自动降级:先改用不带点的临时名(`文件名.tmp-随机数`)重试 PUT+MOVE;仍被拒则退回直接 PUT 目标文件,此后本连接不再尝试 MOVE
- 正常 WebDAV 服务(NAS / Nextcloud 等)行为不变,仍与电脑版一致的隐藏临时名 + MOVE 原子替换
- 降级路径不留任何临时文件;同步数据格式与电脑版完全兼容

### 验证

- 38 项单元测试全过,新增 3 项「拒绝隐藏文件名的 WebDAV」回归(建库、写段、跨轮读取)
- Rust 电脑版 ↔ Kotlin 安卓端 WebDAV 互通测试照常通过

### 安装

下载 `RetainPDF-Android-v0.2.3.apk` 覆盖安装(Android 8.0+ / HarmonyOS 3–4,平板横屏)。签名与之前版本一致,数据保留;装好后点「立即同步」即可。

**Full Changelog**: https://github.com/ZF3373/retain-pdf-android/compare/v0.2.2...v0.2.3

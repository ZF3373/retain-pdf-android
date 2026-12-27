# RetainPDF Android(平板版)

Windows 论文翻译软件 [RetainPDF](https://github.com/ZF3373/retain-pdf) 的安卓平板 companion 应用:
**通过与电脑版完全相同的网盘同步文件夹/协议同步数据**,在平板上阅读电脑翻译好的论文,并把阅读状态、收藏、改名、术语表等改动同步回电脑。

Kotlin + Jetpack Compose 实现,界面参照电脑版(顶部胶囊导航 + 底部悬浮坞、五套皮肤);minSdk 26(Android 8.0),targetSdk 35。

**兼容电脑版最新已发布版 v2026.12.26 的同步格式 7**(上游 [wxyhgk/retain-pdf](https://github.com/wxyhgk/retain-pdf)):
书拆成条目 + 明细表、任务状态纯文本 + 阶段历史、标签/关系、笔记与高亮、AI 对话/消息/记忆同步。
v0.1.0 老库覆盖安装后**自动迁移**(收藏转成笔记条目、旧同步记账改写),旧格式(2–6)同步文件夹连上后自动升到 7,与最新电脑版继续互通。
v0.2.5 起不再抢跑未发布的格式 8:此前版本把文件夹标成 8 会让已发布电脑版报「格式比这个版本新」,
本版会自动把**还没有任何设备数据**的 8 号文件降回 7;若已有数据写入,请换一个空同步文件夹并让电脑版先同步。

## 功能

- **书架**:封面网格、搜索、未读/在读/读完筛选;导入本地 PDF(编号规则与电脑版一致,document_id = 内容 sha256)
- **阅读器**:译文 / 原文·译文双栏对照(同步翻页)/ 原文三种模式,PdfRenderer 渲染、捏合缩放、页码跳转、选段收藏
- **手写批注**：点阅读器顶部的铅笔图标，用普通电容笔、手指或系统可识别的触控笔直接书写。可选颜色和粗细，支持压感、整笔擦除、撤销和重做。点勾号回到阅读模式。
- **整理**:合集、收藏(即笔记条目,与电脑版笔记同步)、术语表编辑
- **AI 问答**(v0.3.0):设置里填 API Key(服务商名单与电脑版相同,Key 只存本机),全局或按书开对话、流式回答;对话写电脑版同一套表,双向同步接着聊
- **同步**:与电脑版同一同步文件夹,两种接入方式(见下);60 秒自动一轮 + 立即同步;显示其它设备、等待区、上次结果
- 翻译本身请在电脑版进行(需要 OCR 与排版引擎),平板负责阅读与整理

### 电容笔书写

普通电容笔按手指输入处理，保持「仅触控笔」关闭即可。设备能单独识别笔尖时，开启「仅触控笔」可用笔书写、手指翻页和缩放。工具栏放不下时可以横向滑动。

抬笔后自动保存到本机，原文、不同翻译任务的译文和各页分别记录。笔迹不会写回 PDF 或同步到电脑，删除书籍也会移除对应笔迹。

同一次阅读中，旋屏或切换原文、译文和对照模式后仍可撤销、重做。阅读器保留最近操作的 8 页历史，原文和译文分开计数，每页最多 64 步。退出阅读器后保留已保存的笔迹，撤销和重做历史随本次阅读结束。

## 与电脑版同步(两种方式任选)

### 方式一:WebDAV(推荐,坚果云等)

1. 电脑版 RetainPDF 设置 → 同步,选 WebDAV,填地址(如 `https://dav.jianguoyun.com/dav/RetainPDF`)、账号、应用密码,开启同步。
2. 平板 App「同步」页选 **WebDAV**,填**同一个地址**、同一账号与应用密码(坚果云在网页端「安全选项」里生成应用密码),打开开关。
3. 点「测试连接」确认,随后「立即同步」。电脑翻译好的书连封面、原文、译文 PDF 一起到平板。

群晖 / Nextcloud / Alist 等任何标准 WebDAV 服务同理,地址填到同步目录一级。

### 方式二:网盘同步到本机的文件夹(SAF)

适合用 FolderSync、坚果云「文件同步」等把网盘目录落到平板本地存储的情况:

1. 电脑版同步方式选「文件夹」,指向网盘客户端在电脑上同步的目录。
2. 平板上用 FolderSync 等把**同一个网盘目录**同步到本机某文件夹。
3. 平板 App「同步」页选 **网盘文件夹**,通过系统文件选择器授权该目录,打开开关。

若所选目录还没有 `format.json`,应用会自动在其下建 `RetainPDF-Sync` 子目录作为同步根(与电脑版行为一致);电脑版那边也要指到这个子目录。

### 同步协议兼容性

完整移植电脑版**格式 7** 同步协议(format.json / devices/<id>/changes JSONL 段 + pack 文件、HLC 混合逻辑时钟逐字段合并、笔记正文冲突副本、删除记录、软外键置空补回、等待区重试、段压缩整理、路径令牌改写、缓存排除、90 天清理),兼容读取格式 2–6 的旧文件夹并自动升级。Kotlin 实现与 Rust 原版引擎(已发布版 v2026.12.26)**双向互通**,详见测试。

## 构建

需要 JDK 17、Android SDK(platform 35)、Gradle 8.9:

```powershell
$env:JAVA_HOME='<JDK17>'
$env:ANDROID_HOME='<Android SDK>'
gradle -p retain-pdf-android :app:assembleRelease
```

产物 `app/build/outputs/apk/release/app-release.apk`(当前用 debug 签名,可直接安装;发布请换成自己的签名)。
安装:`adb install -r app-release.apk`。

## 测试

```powershell
gradle -p retain-pdf-android :app:testDebugUnitTest
```

71 项单元测试

- `SyncKotlinTest`(21):纯 Kotlin 双设备互通(合并、删除、整理、等待区、笔记冲突副本、对话/消息等)
- `InteropTest`(11):Kotlin ↔ **Rust 原版 SyncEngine** 经同一文件夹双向互通(整书到达、路径改写、缓存排除、字段合并、删除复活、压缩互读、术语表、笔记/高亮/对话/记忆)
- `WebDavInteropTest`(2)、`WebDavNoHiddenTest`(3):Kotlin ↔ Rust 经真实 HTTP WebDAV 互通、错误密码报错、隐藏文件兼容
- `LegacyUpgradeTest`(4):v0.1.0 老库原地迁移(幂等)、升级后与最新 Rust 引擎互通
- `ReaderTest`(5)、`GlossaryEntryTest`(3)、`AiClientTest`(6)、`AiModelsTest`(10)、`SerializedSqlTest`(2):阅读器边界、术语字段保留、AI 协议与模型列表、串行事务回归
- `InkTest`(4) 覆盖笔迹坐标、擦除命中、撤销重做和本地存储隔离。

Rust 对照工具在 `tools/interop-check`，依赖原版源码仓库，构建方法见其 README。未找到该工具时，14 项互通测试会自动跳过。
`tools/smoke/` 是模拟器端到端冒烟脚本(造电脑版数据 → 本机 WebDAV → 平板同步 → 阅读器截图)。

### 手写批注模拟器测试

在项目根目录运行以下命令。请使用已解锁的横屏平板模拟器，测试环境为 API 35、2560 × 1600、320 dpi。可用 `-Gradle` 和 `-Adb` 指定工具路径。

```powershell
./tools/smoke/ink/run.ps1 -Serial emulator-5554
```

脚本独立构建、安装并清理 `com.retainpdf.android.inkqa` 及其测试包，使用临时 PDF 和模拟笔事件验证翻页、缩放、旋屏、分栏、任务隔离、整笔擦除、撤销重做、删除清理及进程重启后的恢复。普通电容笔的识别、实际压感和手掌误触仍需真机验证。

## 项目结构

```
app/src/main/java/com/retainpdf/android/
  core/sync/    同步协议(HLC、SyncDb、SyncStore、SyncEngine、Folder/WebDAV/SAF 后端)
  core/db/      SQL 抽象(测试用 JDBC,真机用 Android SQLite)
  data/         AppDatabase、Library(书/合集/笔记/术语表 CRUD)、Schema(与电脑版 v56 列集一致)、Migrations(v0.1.0 老库升级)
  sync/         SyncManager(设置、60s 循环、状态)
  ui/           Compose 界面(书架/阅读器/合集/收藏/术语表/对话/设置,参照电脑版样式)
```

## 限制

- 翻译和 OCR 在电脑版进行;平板负责阅读、整理、同步,并可直接发起新的 AI 问答
- SAF 文件夹方式依赖网盘客户端把文件真正落到本地;纯「网盘 App 内目录」若未暴露给系统文件选择器则不可选,请用 WebDAV 方式
- WebDAV 密码明文存于应用私有数据库(与电脑版一致),依赖 Android 沙箱保护

## v0.3.0 — AI 问答上线:填 API Key 直接聊,对话与电脑版双向同步

应要求补齐与电脑版相同的「填 API Key + AI 交流」能力。此前 AI 问答页只能只读查看电脑同步来的记录,现在平板可以自己提问了。

### 新功能

- **设置 → AI 接口**:与电脑版相同的服务商名单(Qwen / DeepSeek / Anthropic / OpenAI / 智谱 / OpenCode Go / 自定义 API),填 API Key、接口地址、模型,选协议(OpenAI Responses / Anthropic);「检测接口」一键验证。**Key 只存本机、不参与同步**(与电脑版一致)
- **AI 问答页可聊**:新对话(全局或按书,同一本书只有一个开着的主对话,编号规则与电脑版一致)、流式回答边收边显示、失败消息红字提示、删除对话同步到其它设备
- **三种协议直连模型**:`/responses`(OpenAI Responses)、`/chat/completions`(OpenAI chat,智谱自动切换)、`/messages`(Anthropic),流式 SSE 解析与电脑版 model_executor 一致
- **对话进同步**:写电脑版同一套 `ask_conversations` / `ask_conversation_messages` 表,平板上聊的电脑版接着聊,反之亦然;streaming 中的半成品不同步,定稿后才发(与电脑版规则一致)

### 验证

- 49 项单元测试全过:新增 6 项三协议请求/流式解析回归 + 1 项对话双向同步回归(含 streaming 不发、级联删除)
- 模拟器端到端冒烟:填 Key → 新对话 → 提问 → 流式回答落库 → 同步上传 → **已发布版 Rust 引擎(v2026.12.26)收取并还原对话与消息**

### 安装

下载 `RetainPDF-Android-v0.3.0.apk` 覆盖安装(签名一致,数据保留)。到设置 → AI 接口填好 Key 与模型即可开聊。

**Full Changelog**: https://github.com/ZF3373/retain-pdf-android/compare/v0.2.7...v0.3.0
## v0.3.1 — 一键拉取模型,补充 10 项模型拉取测试

补全「从服务商拉取模型」功能,与电脑版 `provider_probe/models.rs` 同一套规矩。

### 新功能

- **设置 → AI 接口**:新增「拉取模型」按钮,填好 API Key 与地址后一键拉取;列表按 id 排序去重、标注 chat/other 类型、显示单价;默认只列对话模型,可搜索、可显示全部。
- **支持 3 种列表形状**:`{"data":[...]}`(OpenAI)、裸数组、`{"models":[...]}`(Gemini);Anthropic 按 `has_more/last_id` 翻页。
- **错误话术对齐**:Key 错误/不支持列模型/超时/重定向等情形,返回人话原因(与电脑版一致)。

### 验证

- 新增 10 项 `AiModelsTest` 回归:形状识别、分类排序、Anthropic 翻页、错误话术
- 实机验证(华为 MatePad 11.5):填 DeepSeek Key → 点「拉取模型」→ 列出数十个对话模型 → 选一个 → 保存 → 提问流式回答

### 安装

下载 `RetainPDF-Android-v0.3.1.apk` 覆盖安装。到设置 → AI 接口 → 点「拉取模型」→ 选一个模型 → 保存。

**Full Changelog**: https://github.com/ZF3373/retain-pdf-android/compare/v0.3.0...v0.3.1
## v0.4.0 — 修复阅读器滑动查看,添加 AI 问答入口

### 修复

- **滑动查看**:将 `PdfPane` 从 `HorizontalPager` 改为 `LazyColumn`,支持连续垂直滚动
- **AI 问答入口**:在阅读器顶部栏右侧加「AI 问答」按钮,点击进入对话列表页(复用 `ConversationsScreen` 逻辑)
- **三种模式**:译文/对照/原文阅读 + AI 问答页

### 验证

- 代码编译通过,构建成功
- 模拟器端到端测试:打开 PDF → 纵向滑动查看各页 → 点击 AI 问答按钮 → 进入对话列表 → 新建对话

### 安装

下载 `RetainPDF-Android-v0.4.0.apk` 覆盖安装(签名一致,数据保留)。

**Full Changelog**: https://github.com/ZF3373/retain-pdf-android/compare/v0.3.2...v0.4.0

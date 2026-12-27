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

# ClipFlow Studio · AI 漫剧 / 小说推文 / 科普动画无限节点工坊 (MVP)

基于 **Vue 3 + Vue Flow** 与 **Spring Boot 3 (JDK 21) + MyBatis-Plus 3.5 + FFmpeg** 构建的一站式 AI 短视频无限节点工作流平台。

## 核心架构亮点
- **无限节点工作流（Vue Flow + DAG 引擎）**：7 种标准创作节点（`TEXT_INPUT → CHUNK → CHARACTER_BIBLE → SCRIPT → STORYBOARD → MEDIA_BATCH → COMPOSE`），基于 Kahn 拓扑排序 + `SHA-256 inputHash` 增量缓存指纹 + SSE 实时节点状态推送。
- **双层强 Schema 契约**：前端画布与后端共享 `WorkflowGraphSchema`；所有 LLM 输出使用 Java 21 `record` 强类型反序列化 + 自修复重试（`StructuredLlmClient`）。
- **三层记忆（Memory）与上下文压缩（Compression）**：
  - `L1` 短期工作窗口（上片尾句 + 导演近期微调指令）
  - `L2` 结构化角色设定集（`t_character_bible`，精确实体匹配注入外貌词与专属音色）
  - `L3` 滚动摘要压缩（`ContextCompressor` 控制 Token 预算，逐片压缩为 ≤300 字剧情梗概并提取角色状态增量）
- **确定性 DAG + 局部 Agent**：内置 `StoryboardCriticAgent` 质检分镜节奏与运镜多样性，同时提供右侧 `CopilotAgentService`（基于引用传递骨架视图）支持自然语言局部修改节点并只重跑受影响下游分支。
- **以音定画 + FFmpeg 9:16 成片**：JDK 21 虚拟线程并发生成分镜图与 TTS，回填音频真实时长驱动 Ken Burns 运镜与 ASS 字幕烧录。

---

## 快速启动

### 1. 启动后端（Spring Boot 3 + JDK 21）
默认激活 `dev` 环境（自动初始化本地 H2 MySQL 兼容库，默认开启本机官方 **Antigravity LLM + Antigravity 漫剧生图 (`image-generator`) + Edge-TTS 免费中文多角色真人配音**，**无需填写任何外部 API Key 即可跑通真实漫剧分镜出图、真人配音与 1080×1920 MP4 出片**）：

```bash
cd backend
mvn spring-boot:run
```

#### 切换为真实 MySQL 8 或自定义 AI 模型通道
1. 先导入建表脚本：`backend/src/main/resources/schema-mysql.sql`
2. 通过环境变量切换模型通道（支持 `antigravity` / `edge` / `openai` / `mock`）：

```bash
export SPRING_PROFILES_ACTIVE=mysql
export DB_USERNAME=root
export DB_PASSWORD=your_password

# 方式 A（当前默认）：接入本机官方 Antigravity（LLM + 生图）与 Edge-TTS 免费中文真人配音，无需 API Key
export AI_LLM_PROVIDER=antigravity
export AI_IMAGE_PROVIDER=antigravity
export AI_TTS_PROVIDER=edge
# 可选：auto（默认优先 agy CLI，不可用自动切 Python google-antigravity SDK）| cli | sdk
export AI_ANTIGRAVITY_MODE=auto
# 可选：自定义可执行文件路径（未配置时自动探测 ~/.local/bin/agy 与 ~/.local/bin/edge-tts）
# export AI_ANTIGRAVITY_CLI_PATH=/Users/yourname/.local/bin/agy
# export AI_EDGE_TTS_PATH=/Users/yourname/.local/bin/edge-tts

# 方式 B：接入远端 DeepSeek / SiliconFlow Flux / OpenAI 兼容 API
# export AI_LLM_PROVIDER=openai
# export AI_LLM_BASE_URL=https://api.deepseek.com/v1
# export AI_LLM_API_KEY=sk-xxx
# export AI_LLM_MODEL=deepseek-chat
# export AI_IMAGE_PROVIDER=openai
# export AI_IMAGE_BASE_URL=https://api.siliconflow.cn/v1
# export AI_IMAGE_API_KEY=sk-xxx
# export AI_TTS_PROVIDER=openai
# export AI_TTS_BASE_URL=https://api.openai.com/v1
# export AI_TTS_API_KEY=sk-xxx

mvn spring-boot:run
```

### 2. 启动前端（Vue 3 + Vue Flow）

```bash
cd frontend
npm install
npm run dev
```

访问 `http://localhost:5173`，首次启动会自动载入示例漫剧《雨夜荒庙·星辰禁术》，直接点击顶部 **「运行全图」** 即可体验分片、角色记忆抽取、分镜质检、并发出图/TTS 以及 9:16 成片导出。

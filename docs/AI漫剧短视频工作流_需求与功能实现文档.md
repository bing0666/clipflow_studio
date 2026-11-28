# AI 漫剧 / 小说推文 / 科普动画工坊 — MVP 需求文档与功能实现方案

> **产品定位**：基于「无限节点工作流画布」的 AI 短视频创作工坊，面向小说推文、AI 漫剧与科普动画场景。  
> **技术基线**：Vue 3 + TypeScript + Pinia + Vue Flow（前端） / Spring Boot 3.4 + JDK 21 + MyBatis-Plus 3.5.x + MySQL 8（开发态兼容 H2）+ FFmpeg（后端）。  
> **核心理念**：**以音定画**（TTS 音频真实时长驱动分镜运镜与字幕时间轴）+ **静态图 2.5D 运镜优先**（成本低、出片快，后续平滑升级图生视频）+ **双层增量缓存**（节点级 + 单镜级 Hash 指纹，未变更资产绝不重复消耗 AI 算力）。

---

## 第一部分：产品需求文档（PRD）

### 1.1 目标用户与核心痛点

| 目标人群 | 典型场景 | 核心痛点 | 本 MVP 解决方案 |
| :--- | :--- | :--- | :--- |
| 小说推文 / 网文推广者 | 将 1000~5000 字爽文章节快速做成 60~120 秒竖屏推文漫剧 | 长文切分慢、旁白镜头人物频繁换脸、手动对齐配音与画面极耗时 | 段落索引无损分片 + 出场角色列表锁脸 + TTS 时长自动回填对齐 |
| 科普 / 知识类创作者 | 将文章/脚本转化为带插画与配音的 9:16 科普动画 | 找图困难、修改某一句脚本后要重绘整条视频所有镜头 | 无限节点工作流 + 单镜级 Hash 缓存，改单镜台词仅重跑该镜音画 |
| AI 漫剧独立创作者 | 多集连续剧创作，保持画风与人物设定统一 | 传统线性时间轴难以复用设定，长文上下文导致模型失忆 | 可视化 L2 角色记忆节点 + 串行滚动摘要压缩 + 确定性 DAG 编排 |

### 1.2 MVP 范围界定（防范围蔓延）

- **In-Scope（MVP 必做）**
  1. **无限节点画布**：拖拽、缩放、小地图、连线端口合法性校验、单节点编辑、节点级实时状态展示、单分支增量重跑与运行中途取消。
  2. **段落索引无损分片（Chunking）**：支持长文按自然语义编号切分（LLM 仅输出起止段落号，后端无损截取原文）+ 串行滚动摘要压缩。
  3. **角色/世界观记忆卡（Story Bible）**：自动抽取并允许手动编辑角色名称、别名、锁定英文外貌词与专属 TTS 音色/语速。
  4. **脚本生成（Script）**：按分片生成结构化口播/对话台词，显式区分**配音说话人（`speakerKey`）**与**画面出场角色列表（`characterKeys`）**，支持在线编辑。
  5. **分镜非破坏性增强（Storyboard）**：保留用户已校对的台词与说话人，自动优化运镜多样性并按 `characterKeys` 精准注入多角色外貌锁定词（解决旁白解说镜头换脸问题）。
  6. **并发媒体与单镜缓存（Media Batch）**：按角色音色合成音频并探测真实时长（`ffprobe` / PCM 采样计算），并发生成 `1080×1920` 分镜图；支持单镜 AI 重绘、**本地自定义图片上传替换**、单镜重配 TTS 与单镜失败隔离。
  7. **画布合成与导出（Compose）**：右侧 `9:16` 实时画布联播与 MP4 双模预览面板 + 后端 FFmpeg 超采样防抖运镜合成 `1080×1920` MP4。
  8. **节点内微 Agent 与画布 Copilot（MVP 闭环）**：内置分镜质检微 Agent（`StoryboardCriticAgent`）+ 右侧自然语言对话 Copilot（基于剧集骨架视图按需修改单镜并触发局部增量重跑）。

- **Out-of-Scope（MVP 暂不做）**
  - 复杂多轨道非线性专业剪辑（关键帧曲线、AE 级粒子特效）。
  - 自训练 LoRA 模型微调（MVP 通过结构化外貌 Prompt + 固定 Seed / 自定义上传定妆图实现一致性）。
  - 多平台自动发布与数据回流分析。
  - 复杂多租户计费与支付系统（MVP 仅做项目隔离与每次运行 Token 用量统计）。

### 1.3 核心模块功能需求

#### M1. 无限节点工作流画布（Vue Flow）
- **画布基础操作**：无限平移缩放、小地图（MiniMap）、画布控制栏、节点连线拓扑环检测与首尾节点端口校验（禁止向 `TEXT_INPUT` 连入或从 `COMPOSE` 连出）。
- **核心节点类型（共 7 种标准节点）**：
  1. `TEXT_INPUT`（原始文本与画风）：粘贴小说/科普正文、配置全局画风预设（日漫赛璐璐 / 国风厚涂 / 赛博霓虹 / 科普扁平 2.5D）与画幅（默认 `9:16`）。
  2. `CHUNK`（智能分片 + 滚动压缩）：展示无损切分后的段落卡片列表与每片截止时的全局滚动摘要。
  3. `CHARACTER_BIBLE`（L2 角色记忆卡）：可视化角色卡列表（角色名、别名、英文外貌锁定 Prompt、绑定 TTS 音色与语速、动态状态备注），修改后自动使受影响下游分镜缓存失效。
  4. `SCRIPT`（多角色口播脚本）：展示每镜「配音说话人 + 画面出场角色标签 + 台词 + 情绪」，支持直接编辑保存。
  5. `STORYBOARD`（分镜导演 Agent）：非破坏性补全/优化每个镜头的画面英文 Prompt 与运镜方式（`zoom_in` / `zoom_out` / `pan_left` / `pan_right` / `static`），注入本镜所有出场角色的外貌词。
  6. `MEDIA_BATCH`（并发出图 + TTS 对齐）：并行生成并展示每镜的缩略图（支持**单镜 AI 重绘**与**本地 PNG/JPG/WEBP 上传替换**）、TTS 音频试听条及真实时长（`durationMs`）。
  7. `COMPOSE`（`9:16` 成片合成）：烧录高精度 ASS 字幕、合成 `1080×1920` 运镜视频并提供在线播放与 MP4 下载入口。
- **双层增量运行机制**：
  - 支持「运行全图（智能缓存）」、「强制全量重跑」、「从当前节点向下游增量重跑」及「运行中一键停止」。
  - **节点级缓存**：未变更节点直接跳过并展示“命中缓存”状态徽标。
  - **单镜级缓存**：当仅修改第 1 镜台词或修改某角色外貌时，`MEDIA_BATCH` 内部比对每镜 `imagePromptHash` 与 `ttsHash`，未受影响的其余分镜 100% 复用已有图片与音频（零重复 AI 调用）。

#### M2. 段落索引无损分片与上下文压缩
- 支持 `300~10000` 字长文本输入：后端先按自然段落与句末标点预切分为带编号的原子段落 `[P1]..[PN]`，LLM 仅输出分段起止段落号 `[startParagraph, endParagraph]` 与标题，后端 Java 代码据此**无损拼接原文**，彻底杜绝长文输出触碰 `max_tokens` 截断或篡改原文。
- 分片按序**同步串行**维护**全局滚动摘要（Rolling Summary）**与角色状态增量（Entity Delta），确保处理第 `i` 片时第 `i-1` 片的摘要已确定落库。

#### M3. 角色记忆库（Story Bible）与旁白镜头锁脸
- 首次解析分片时自动提取主要出场角色设定，并初始化默认 `narrator`（旁白）记忆卡；后续重跑保留用户手动微调过的角色设定不被覆盖。
- **说话人与出场角色解耦**：每条分镜同时维护 `speakerKey`（决定谁发声配音）和 `characterKeys`（决定画面中有谁出场）。即使 `speakerKey = "narrator"`（旁白解说男女主动作），只要 `characterKeys` 包含对应角色，分镜 Prompt 仍会自动注入所有出场角色的外貌锁定词。

#### M4. 脚本与分镜生成（三层字数梯度 + 非破坏性增强）
- **单镜台词三层字数梯度规则**：
  1. **生成引导目标（Soft Target）**：Prompt 引导单镜口播/对白控制在 `15~40` 字，贴合短视频快节奏听感；
  2. **质检自动切分阈值（Critic Split）**：`SCRIPT` 阶段内置 `StoryboardCriticAgent`，若单句超过 `45` 字则自动在自然标点处拆分为两个递进镜头并错开运镜；
  3. **强校验拦截上限（Hard Schema Cap）**：`StructuredLlmClient` 反序列化校验单句硬上限 `60` 字，超限触发带字段级错误信息的 Self-Repair 重试（上限 2 次）。
- **非破坏性分镜增强**：`STORYBOARD` 节点仅在既有 `t_scene_asset` 记录上优化运镜多样性与画面 Prompt（自动剥离旧角色前缀并重注最新 L2 外貌词），**严禁删除记录或覆写用户在 `SCRIPT` 节点手动校对过的台词与说话人**。

#### M5. 多角色 TTS 与“以音定画”
- 按 `speakerKey` 路由至角色专属音色与语速（默认旁白 `1.15x`、角色对白 `1.12x`），通过虚拟线程 + `Semaphore` 限流批量生成音频。
- 通过 `ffprobe`（或本地 WAV PCM 采样帧长）读取音频精确时长 `durationMs` 回填至分镜表；单镜画面渲染时长严格设为 `durationMs + 200ms`（尾部 `apad` 呼吸停顿），确保音画与字幕零累计误差。

#### M6. 成片合成与导出
- 调用后端 FFmpeg 管线，对每镜执行 **2 倍超采样防抖 Ken Burns 运镜** + 段首尾平滑淡入淡出，经无损 `concat` 拼接后烧录 `1080×1920` ASS 字幕，输出标准 `1080×1920`、`30fps`、`H.264 (yuv420p) / AAC`、`+faststart` MP4 文件；若开发机未安装 FFmpeg，前端自动平滑切换为 `9:16` 实时画布音画联播模式。

---

## 第二部分：系统架构与功能实现方案

### 2.1 总体架构图

```mermaid
flowchart TD
    subgraph Frontend["前端层 (Vue 3 + TypeScript + Pinia)"]
        VF["Vue Flow 无限节点画布"]
        NP["7种标准工作流节点组件"]
        INSP["右侧检查器 (节点编辑 / 9:16双模预览 / Copilot)"]
        SSE_C["EventSource SSE 实时订阅客户端"]
    end

    subgraph Backend["后端层 (Spring Boot 3.4 + JDK 21 + MyBatis-Plus 3.5)"]
        API["ProjectController / SceneController / WorkflowRunController"]
        DAG["DagExecutionEngine (拓扑排序 + 项目互斥锁 + 数据感知Hash + 取消中断)"]
        EXEC["NodeExecutor 策略族 (Chunk / Character / Script / Storyboard / Media / Compose)"]
        AGENT["Agent 层 (StructuredLlmClient + StoryboardCriticAgent + CopilotAgentService)"]
        MEM["MemoryManager & ContextCompressor (L1工作窗 / L2角色库 / L3滚动摘要)"]
        GW["AiGateway + AntigravityLocalClient (支持 Mock / DeepSeek API / 本机Antigravity桥接)"]
        FF["FfmpegRenderManager (2x超采样防抖运镜 + ASS字幕烧录)"]
    end

    subgraph Storage["存储与外部模型 (MVP单机开箱即用，二期平滑扩展分布式)"]
        DB[("MySQL 8 / Dev H2 (5张核心业务表)")]
        L1_MEM[("进程内有界LRU缓存 (二期可替换Redis)")]
        FS[("本地静态资产存储 /files (二期可替换MinIO/OSS)")]
        EXT["本机 Antigravity CLI/SDK (免Key) / OpenAI兼容 API / 本地Mock引擎"]
    end

    VF <--> API
    INSP <--> API
    SSE_C <-- "node_status / scene_ready / workflow_done / workflow_error" --> API
    API --> DAG
    DAG --> EXEC
    EXEC --> AGENT
    EXEC --> MEM
    AGENT --> GW
    EXEC --> GW
    EXEC --> FF
    MEM <--> DB
    MEM <--> L1_MEM
    DAG <--> DB
    GW <--> EXT
    GW --> FS
    FF <--> FS
```

### 2.2 核心工作流执行时序图

```mermaid
sequenceDiagram
    participant U as Vue Flow 前端
    participant C as REST & SSE Controller
    participant E as DagExecutionEngine
    participant N as NodeExecutors
    participant M as Memory & Compressor
    participant AI as AiGateway (虚拟线程 + Semaphore)
    participant FF as FfmpegRenderManager

    U->>C: POST /api/projects/{id}/runs (fromNodeId, forceRerun)
    C->>E: tryAcquireProjectLock(projectId, runId) 防并发重入
    C-->>U: 返回 WorkflowRunVO (runId)
    U->>C: GET /api/runs/{runId}/events (建立 SSE 订阅，支持历史事件重放)
    C->>E: 启动 JDK 21 虚拟线程异步执行拓扑图
    loop 按 Kahn 拓扑序遍历节点
        E->>N: 计算 inputHash (含节点Config + 上游Hash + 业务表数据指纹)
        alt 命中节点缓存且产物存在
            E-->>U: SSE [node_status]: status=DONE, cached=true
        else 需要执行节点
            E-->>U: SSE [node_status]: status=RUNNING, cached=false
            N->>M: CHUNK阶段按序同步生成 RollingSummary + EntityDelta；SCRIPT阶段组装限额Prompt
            N->>AI: StructuredLlmClient 强Schema调用 + Critic微Agent质检
            par MEDIA_BATCH 虚拟线程并发 (单镜Hash未变直接跳过)
                N->>AI: 生图 (1080x1920) -> 写入 image_prompt_hash
                N->>AI: TTS合成 + ffprobe测长 -> 回填 durationMs 与 tts_hash
                N-->>U: SSE [scene_ready]: sceneId, imageUrl, audioUrl, durationMs
            end
            N->>FF: COMPOSE阶段: 2x超采样运镜分段 + concat无损拼接 + ASS烧录
            E->>E: 独立更新 t_project.node_states_json (不触碰画布乐观锁 version)
            E-->>U: SSE [node_status]: status=DONE, cached=false
        end
    end
    E-->>U: SSE [workflow_done]: runId, status=SUCCESS, tokenUsage, videoUrl
```

---

### 2.3 双层 Schema 契约实现

#### 1. 画布静态拓扑与运行态解耦（`t_project.graph_json` + `t_project.node_states_json`）
- **设计要点**：画布仅存拓扑、配置与轻量引用摘要（Pass-by-Reference），大文本与分镜资产存独立业务表；同时将前端拖拽编辑的 `graph_json`（受 `version` 乐观锁保护）与后台运行引擎高频刷新的 `node_states_json` **物理字段解耦**，读取详情时在内存合并返回，彻底避免工作流运行期间用户拖动节点触发 `409 Conflict` 或状态互相覆盖。

```json
{
  "schemaVersion": "1.0",
  "viewport": { "x": 40, "y": 80, "zoom": 0.85 },
  "nodes": [
    {
      "id": "node_input",
      "type": "TEXT_INPUT",
      "position": { "x": 40, "y": 180 },
      "data": {
        "label": "原始文本与画风",
        "config": { "stylePreset": "anime_cel", "aspectRatio": "9:16" },
        "status": "DONE",
        "inputHash": "9f2c8d104a7b1e32",
        "outputRef": { "chars": 412, "aspectRatio": "9:16" },
        "summary": "已载入 412 字 · anime_cel"
      }
    },
    {
      "id": "node_storyboard",
      "type": "STORYBOARD",
      "position": { "x": 1020, "y": 180 },
      "data": {
        "label": "分镜导演 Agent",
        "config": { "enableCritic": true, "maxWordsPerScene": 45 },
        "status": "DONE",
        "inputHash": "3b1a77e9021cf408",
        "outputRef": { "sceneCount": 6 },
        "summary": "导演质检完成：共 6 镜（已按出场角色列表精准注入锁脸词）"
      }
    }
  ],
  "edges": [
    { "id": "e_1", "source": "node_input", "sourceHandle": "out", "target": "node_chunk", "targetHandle": "in" }
  ]
}
```

#### 2. LLM 结构化输出 Schema（JDK 21 `record` + 自修复校验 `LlmSchemas.java`）
所有 LLM 调用统一经 `StructuredLlmClient` 执行 JSON 提取、Jackson 强类型反序列化与业务规则校验：

```java
// 1. 段落索引无损分片与角色提取 Schema（LLM 仅返回段落起止编号，不复写万字原文）
public record ChunkBoundaryOutput(
    List<ChunkSpan> chunks,
    List<CharacterExtract> characters
) {
    public record ChunkSpan(int seq, String title, int startParagraph, int endParagraph, String summary) {}
    public record CharacterExtract(String charKey, String name, List<String> aliases, String appearanceEn, String gender) {}
}

// 2. 脚本与分镜输出 Schema（显式拆分说话人 speakerKey 与画面出场角色 characterKeys）
public record StoryboardOutput(
    String chunkTitle,
    List<SceneDraft> scenes
) {
    public record SceneDraft(
        int seq,
        String speakerKey,          // 配音说话人：命中 L2 charKey 或 "narrator"
        List<String> characterKeys, // 画面出场角色列表：即使旁白解说也锁定出场人物外貌
        String narration,           // 引导 15~40 字 | Critic >45 字切分 | 硬校验上限 60 字
        String emotion,             // calm | tense | angry | sad | excited | whisper
        String visualPromptEn,      // 镜头景别/主体动作/环境光影（不含全局画风后缀）
        String cameraMotion         // zoom_in | zoom_out | pan_left | pan_right | static
    ) {}
}
```

> **校验与自修复闭环（Self-Repair Loop）**：  
> 拿到模型响应后执行：① 剥离 Markdown 代码块并做强类型反序列化；② 执行自定义业务校验器（如 `scenes` 非空、单句不超 `60` 字、段落区间连续无遗漏）。若失败，将具体违规字段错误列表追加至修复 Prompt 自动重试（默认上限 `2` 次），仍失败则中断当前节点并返回明确业务错误。

---

### 2.4 记忆（Memory）与上下文压缩（Compression）实现

#### 1. 三层记忆落地设计

| 层级 | MVP 存储介质（二期扩展） | 数据内容 | 写入时机 | 读取与注入时机 |
| :--- | :--- | :--- | :--- | :--- |
| **L1 短期工作记忆** | 进程内有界 LRU Map（二期可切 Redis TTL 24h） + `t_story_chunk.tail_excerpt` | 上一分片末尾 `150` 字原文；当前项目最近 `5` 条 Copilot 导演微调指令 | 分片落库时 / Copilot 对话执行时 | 拼装当前分片脚本 Prompt 时按预算注入，确保跨片台词衔接自然 |
| **L2 结构化实体记忆** | MySQL (`t_character_bible`) | 角色卡（`char_key`, `name`, `aliases_json`, `appearance_en`, `voice_id`, `speech_rate`, `state_notes`） | `CHUNK` 首次抽取写入（不覆盖已有人工修改）+ 画布手动编辑 | ① `SCRIPT` 按姓名/别名精准匹配本片出场角色注入；② `STORYBOARD` 按每镜 `characterKeys` 注入所有出场人物外貌词 |
| **L3 跨片滚动摘要** | MySQL (`t_story_chunk.rolling_summary`) | 截至当前分片的 `≤280` 字全局滚动剧情摘要 | **`CHUNK` 阶段按分片顺序同步串行压缩落库** | `SCRIPT` 处理第 `i` 片时确定性读取第 `i-1` 片的滚动摘要（无异步竞态） |

#### 2. 上下文压缩与 Token 预算守护（`ContextCompressor`）

1. **固定窗口优先级预算组装（默认总输入上限 `6000 tokens`）**：
   - **P1（不可裁剪）**：System Prompt + JSON Schema 约束（预留约 `900 tokens`）
   - **P2（不可裁剪）**：当前第 `i` 片原文 + 全局画风后缀
   - **P3（精准实体注入）**：本片命中角色（姓名或别名出现）的 L2 设定卡与当前动态状态
   - **P4（超限自动截断至 140 字）**：第 `i-1` 片的全局滚动摘要（常规上限 `300` 字）
   - **P5（超限优先丢弃）**：第 `i-1` 片末尾衔接原文（`150` 字）与近期 L1 微调指令
2. **串行滚动摘要与状态增量提取**：
   - 输入：`prevSummary` + `currentChunkText` + `existingCharKeys`
   - 输出强 Schema：`{ "newRollingSummary": "...", "entityDeltas": [{ "charKey": "char_linfeng", "stateUpdate": "获得星辰玉简" }] }`
   - 立即同步更新 `t_story_chunk.rolling_summary` 并合并追加至 `t_character_bible.state_notes`（自动保留最新 `300` 字状态轨迹）。
3. **面向 Copilot 的骨架引用传递压缩（Skeleton View）**：
   - Copilot 不读取长篇小说原文或图片字节，仅读取单行一镜的精简骨架视图：
     `[S1 | sceneId=186201 | speaker=narrator | chars=["char_linfeng"] | tense | 3420ms | zoom_in | 暴雨倾盆的深夜...]`。

---

### 2.5 Agent 与确定性 DAG 编排实现

#### 1. 确定性 DAG 执行引擎（`DagExecutionEngine` + `NodeExecutor` 策略模式）
- **拓扑排序与校验**：基于 Kahn 算法做拓扑排序并检测环路（Cycle Detection），校验首尾节点连线合法性。
- **双层缓存指纹体系（杜绝人工改词漏跑与全量重跑浪费）**：
  1. **节点级数据感知指纹**：
     $$\text{inputHash} = \text{SHA256}\big(\text{nodeType} \parallel \text{nodeConfig} \parallel \text{sortedUpstreamHashes} \parallel \text{dataFingerprint}\big)$$
     其中 `dataFingerprint` 由各 `NodeExecutor` 对其底层业务表关键字段计算摘要。因此当用户通过 REST 接口手动改了某镜台词、上传了自定义图片或修改了角色卡外貌时，下游 `STORYBOARD` / `MEDIA_BATCH` / `COMPOSE` 的 `dataFingerprint` 会立即变化，绝不会误命中过期缓存。
  2. **单镜级细粒度媒体指纹（`MEDIA_BATCH` 内部）**：
     - `image_prompt_hash = SHA256(visualPromptEn + stylePromptEn)`（手动上传图片标记为 `manual:<hash>` 予以保护，直至用户主动修改该镜画面 Prompt）。
     - `tts_hash = SHA256(narration + voiceId + speechRate + emotion)`。
     - 当改了第 1 镜台词或某个角色外貌重跑时，`MEDIA_BATCH` 仅对 Hash 发生变化的镜头发起生图/TTS 请求，其余镜头直接复用本地已有资产。
- **并发控制（JDK 21 虚拟线程 + `Semaphore`）**：
  - 使用 `Executors.newVirtualThreadPerTaskExecutor()` 并行调度各分镜媒体生成；
  - `AiGateway` 构造器内初始化生图 `Semaphore`（默认 `5`）与 TTS `Semaphore`（默认 `8`）防止触发上游 `429` 限流；虚拟线程路径全程无 `synchronized` 包裹阻塞 I/O。

#### 2. 节点内微 Agent（`StoryboardCriticAgent`）
- 检查并自动修正 `speakerKey` 合法性（非法键回退 `narrator`）、连续相同运镜（连续 `≥2` 镜同运镜自动轮换 `zoom_in / pan_right / zoom_out / pan_left`）及长句切分（仅在 `SCRIPT` 初生阶段对 `>45` 字长句按标点切分，`STORYBOARD` 阶段保持 `allowLineSplitting=false` 以保护用户已确认的分镜序号与台词）。

#### 3. 画布 Copilot Agent 原子工具集（`CopilotAgentService`）
- `get_workflow_skeleton`：生成全剧轻量分镜骨架与角色摘要；
- `inspect_scene`：按 `sceneId` 读取单镜完整参数；
- `patch_scene`：局部修改单镜 `narration` / `speakerKey` / `characterKeys` / `emotion` / `cameraMotion` / `visualPromptAppend`；
- `trigger_partial_rerun`：从指定下游节点（如 `node_media`）触发增量重跑，自动复用未受影响分镜缓存并重新合成成片。

---

### 2.6 数据库表结构设计（MySQL 8 生产脚本，兼容 H2 开发模式）

> 遵循规范：雪花算法 `BIGINT` 主键（`JsonConfig` 全局序列化为 `String` 防前端精度丢失）、逻辑删除 `deleted`、画布乐观锁 `version`、审计时间自动填充。针对 `t_character_bible` 的逻辑删除唯一约束冲突问题，使用 MySQL 8 **虚拟生成列 `active_char_key`** 实现“仅未删除记录唯一”。

```sql
-- 1. 项目与画布主表（静态拓扑 graph_json 与动态运行态 node_states_json 物理分离）
CREATE TABLE IF NOT EXISTS t_project (
    id               BIGINT PRIMARY KEY COMMENT '雪花ID',
    title            VARCHAR(128) NOT NULL COMMENT '项目标题',
    category         VARCHAR(32)  NOT NULL DEFAULT 'COMIC_DRAMA' COMMENT 'COMIC_DRAMA/NOVEL_PROMO/SCIENCE',
    style_preset     VARCHAR(64)  NOT NULL DEFAULT 'anime_cel' COMMENT '全局画风预设',
    style_prompt_en  TEXT         COMMENT '全局画风英文后缀',
    aspect_ratio     VARCHAR(16)  NOT NULL DEFAULT '9:16' COMMENT '画幅比例',
    source_text      LONGTEXT     COMMENT '原始长文本',
    graph_json       LONGTEXT     COMMENT 'Vue Flow 画布静态拓扑与节点配置JSON',
    node_states_json LONGTEXT     COMMENT '各节点最新运行状态与inputHash缓存JSON(与画布拖拽乐观锁解耦)',
    final_video_url  VARCHAR(512) COMMENT '最新成片URL',
    version          INT          NOT NULL DEFAULT 0 COMMENT '画布编辑乐观锁版本号',
    deleted          TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
    create_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='短视频工作流项目表';

-- 2. L2 角色与世界观记忆表（虚拟列 active_char_key 规避 deleted=1 多次删除唯一键冲突）
CREATE TABLE IF NOT EXISTS t_character_bible (
    id               BIGINT PRIMARY KEY COMMENT '雪花ID',
    project_id       BIGINT       NOT NULL,
    char_key         VARCHAR(64)  NOT NULL COMMENT '程序引用唯一键 如 char_linfeng',
    name             VARCHAR(64)  NOT NULL COMMENT '角色名称',
    aliases_json     TEXT         COMMENT '别名数组JSON ["少年","黑衣人"]',
    appearance_en    TEXT         NOT NULL COMMENT '锁定外貌英文Prompt',
    voice_id         VARCHAR(64)  NOT NULL COMMENT '绑定的TTS音色ID',
    speech_rate      DECIMAL(3,2) NOT NULL DEFAULT 1.15 COMMENT '语速倍率',
    state_notes      TEXT         COMMENT '动态状态增量记忆(如受伤/换装)',
    ref_image_url    VARCHAR(512) COMMENT '角色参考定妆照URL(可选)',
    deleted          TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
    active_char_key  VARCHAR(64)  GENERATED ALWAYS AS (IF(deleted = 0, char_key, NULL)) VIRTUAL,
    create_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_proj_active_char (project_id, active_char_key),
    KEY idx_char_project (project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='L2角色记忆设定表';

-- 3. 文本分片与滚动压缩摘要表
CREATE TABLE IF NOT EXISTS t_story_chunk (
    id              BIGINT PRIMARY KEY COMMENT '雪花ID',
    project_id      BIGINT       NOT NULL,
    seq             INT          NOT NULL COMMENT '分片顺序号(从1开始)',
    title           VARCHAR(128) COMMENT '分片小标题',
    raw_text        TEXT         NOT NULL COMMENT '后端按段落边界无损截取的分片原文',
    rolling_summary TEXT         COMMENT '截至本片的全局滚动摘要(<=300字)',
    tail_excerpt    VARCHAR(300) COMMENT '本片末尾原文(供下一片L1衔接)',
    deleted         TINYINT      NOT NULL DEFAULT 0,
    create_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_chunk_proj_seq (project_id, seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文本分片与压缩记忆表';

-- 4. 分镜与媒体资产表（说话人与出场角色分离 + 单镜级缓存指纹 + 单镜失败原因）
CREATE TABLE IF NOT EXISTS t_scene_asset (
    id                   BIGINT PRIMARY KEY COMMENT '雪花ID',
    project_id           BIGINT       NOT NULL,
    chunk_id             BIGINT       NOT NULL,
    seq                  INT          NOT NULL COMMENT '全局分镜顺序号',
    speaker_key          VARCHAR(64)  NOT NULL DEFAULT 'narrator' COMMENT '说话人Key(驱动TTS音色)',
    character_keys_json  TEXT         COMMENT '本镜画面出场角色Key数组JSON(驱动生图外貌锁脸)',
    narration            TEXT         NOT NULL COMMENT '口播/对话文本',
    emotion              VARCHAR(32)  NOT NULL DEFAULT 'calm',
    visual_prompt_en     TEXT         NOT NULL COMMENT '分镜主体英文Prompt',
    camera_motion        VARCHAR(32)  NOT NULL DEFAULT 'zoom_in',
    image_url            VARCHAR(512) COMMENT '生成的分镜图URL',
    image_seed           BIGINT       COMMENT '生图随机种子',
    image_prompt_hash    VARCHAR(64)  COMMENT '单镜生图输入指纹(命中则跳过重绘)',
    audio_url            VARCHAR(512) COMMENT 'TTS音频URL',
    duration_ms          INT          NOT NULL DEFAULT 3000 COMMENT '音频真实时长(ms)，决定画面时长',
    tts_hash             VARCHAR(64)  COMMENT '单镜TTS输入指纹(命中则跳过重配)',
    subtitle_json        TEXT         COMMENT '字幕时间戳与样式JSON',
    status               VARCHAR(32)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PLANNED/GENERATING/READY/FAILED',
    error_message        TEXT         COMMENT '单镜生成失败或敏感词拦截原因',
    version              INT          NOT NULL DEFAULT 0,
    deleted              TINYINT      NOT NULL DEFAULT 0,
    create_time          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_scene_chunk (chunk_id, seq),
    KEY idx_scene_proj (project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='分镜脚本与音画资产表';

-- 5. 工作流运行批次与节点缓存快照表
CREATE TABLE IF NOT EXISTS t_workflow_run (
    id              BIGINT PRIMARY KEY COMMENT '雪花ID',
    project_id      BIGINT       NOT NULL,
    trigger_node_id VARCHAR(64)  COMMENT '触发起点节点ID(空代表全图)',
    status          VARCHAR(32)  NOT NULL COMMENT 'PENDING/RUNNING/SUCCESS/FAILED/CANCELED',
    node_cache_json LONGTEXT     COMMENT '各节点本次执行的inputHash与摘要快照',
    token_usage     INT          NOT NULL DEFAULT 0 COMMENT '本次消耗总Token数',
    error_message   TEXT         COMMENT '失败或取消原因',
    start_time      DATETIME,
    end_time        DATETIME,
    deleted         TINYINT      NOT NULL DEFAULT 0,
    create_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_run_proj (project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='工作流运行记录表';
```

---

### 2.7 核心 API 与 SSE 协议设计

#### REST API 清单（统一返回 `BaseResponse<T>`）

| 模块 | Method & Path | 说明 |
| :--- | :--- | :--- |
| 项目画布 | `GET /api/projects` | 获取项目摘要列表（按更新时间倒序） |
| 项目画布 | `POST /api/projects` | 创建项目并初始化默认 7 节点无限画布模板 |
| 项目画布 | `GET /api/projects/{id}` | 获取项目详情、合并最新运行态的 `graphJson`、角色卡、分片与分镜列表 |
| 项目画布 | `PUT /api/projects/{id}/graph` | 保存前端画布节点位置、连线与全局文本/画风配置（带 `version` 乐观锁） |
| 角色记忆 | `PUT /api/projects/{id}/characters/{charId}` | 编辑 L2 角色外貌锁定词、别名、绑定音色与语速 |
| 分镜编辑 | `PUT /api/scenes/{sceneId}` | 修改单镜台词、说话人、出场角色列表 `characterKeys`、画面 Prompt 与运镜 |
| 单镜重绘 | `POST /api/scenes/{sceneId}/regenerate-image` | 单独 AI 重绘某一张分镜图并刷新 `imagePromptHash` |
| 单镜传图 | `POST /api/scenes/{sceneId}/upload-image` | `multipart/form-data` 上传本地 PNG/JPG/WEBP 替换单镜画面（写入 `manual:` 保护指纹） |
| 单镜重配 | `POST /api/scenes/{sceneId}/regenerate-tts` | 单独重新合成某镜 TTS，探测真实 `durationMs` 并刷新 `ttsHash` |
| 工作流执行 | `POST /api/projects/{id}/runs` | 触发全图或从 `fromNodeId` 开始的增量执行（带项目级防并发互斥锁） |
| 运行状态 | `GET /api/runs/{runId}` | 查询单次运行批次状态、消耗 Token 与错误信息 |
| 取消运行 | `POST /api/runs/{runId}/cancel` | 中断正在执行的虚拟线程任务并释放项目运行锁，状态置为 `CANCELED` |
| 实时推流 | `GET /api/runs/{runId}/events` | **SSE 长连接**（含内存有界历史事件重放，防止前端建连微延迟丢包） |
| 画布助手 | `POST /api/projects/{id}/copilot` | 发送自然语言导演指令，自动执行 `patch_scene` 与局部增量重跑 |

#### SSE 事件格式规范（前后端统一小写蛇形命名）
```text
event: node_status
data: {"runId":"186991","nodeId":"node_storyboard","type":"STORYBOARD","status":"DONE","cached":false,"summary":"导演质检完成：共 6 镜"}

event: scene_ready
data: {"sceneId":"186201","seq":1,"imageUrl":"/files/projects/1/images/s_1.png","audioUrl":"/files/projects/1/audio/s_1.wav","durationMs":3420,"status":"READY"}

event: workflow_done
data: {"runId":"186991","status":"SUCCESS","tokenUsage":1280,"videoUrl":"/files/projects/1/videos/final_1732.mp4"}

event: workflow_error
data: {"runId":"186991","status":"FAILED","message":"部分分镜媒体生成失败（其余成功分镜已保留缓存）：第3镜(...)"}
```

---

### 2.8 FFmpeg 视频合成管线实现（`1080×1920` 超采样防抖运镜 + 零漂移字幕）

通过 `FfmpegRenderManager`（`ProcessBuilder` + 超时强杀 + 临时工作目录 `finally` 清理）分 3 步稳定出片：

1. **单镜视频段生成（`2x` 超采样防抖 `zoompan` + 精确 `durationMs + 200ms`）**：
   - 单镜实际时长固定为 `segDurationMs = durationMs + 200`（音频滤镜 `-af apad=pad_dur=0.2` 补齐 `200ms` 呼吸停顿，`-t` 精确截断）。
   - **解决 `zoompan` 低分抖动**：先通过 `scale=2160:3840`（平移镜头 `2460:3840`）进行 2 倍超采样放大，再执行 `zoompan` 平滑缩放/平移至 `1080×1920@30fps`，消除整数像素取整导致的画面锯齿抖动。
   - 段首尾叠加轻量不改时长的黑场柔化（`fade=t=in:st=0:d=0.12,fade=t=out:st=dur-0.15:d=0.15`）。
2. **零累计漂移拼接 + 生成 `1080×1920` ASS 字幕**：
   - 采用 FFmpeg `-f concat` 无损拼接各分镜段（**不使用会吞噬重叠时长的 `xfade`**，从根源保证总时长严格等于 `∑(durationMs + 200ms)`）。
   - 生成 `PlayResX: 1080, PlayResY: 1920` 的 `.ass` 字幕文件，时间轴游标每镜严格递增 `cursorMs += durationMs + 200`，与音频波形毫秒级对齐（每 16 字自动换行）。
3. **烧录字幕、软字幕降级与 Faststart 封装**：
   - 自动探测宿主机 FFmpeg 是否包含 `libass` 滤镜：若支持则烧录 `.ass` 样式字幕；若宿主机为精简版 FFmpeg（未编译 `libass`），则自动无损封装零漂移 `.srt`（`mov_text`）内嵌字幕流，输出 `libx264` + `yuv420p` + `aac` + `-movflags +faststart`。

---

### 2.9 并发防呆、失败隔离与异常兜底策略

1. **同项目并发运行互斥与随时取消**：
   - `DagExecutionEngine` 维护项目级运行锁 `activeProjectRuns`：同一 `projectId` 若已有任务处于 `RUNNING`，重复点击运行立即返回 `409 CONFLICT` 提示，防止双线程并发修改分片/分镜表造成数据错乱。
   - 用户点击「停止运行」调用 `POST /api/runs/{runId}/cancel`，立即设置取消标志并 `interrupt()` 对应虚拟线程（包括终止正在阻塞的 FFmpeg 子进程），安全释放项目锁。
2. **单镜生图/审核拦截局部失败隔离（Partial Failure Isolation）**：
   - 网文打斗台词偶发触发上游生图内容安全拦截（`400`）或网络抖动时，`MediaBatchNodeExecutor` 捕获单镜异常，仅将该镜标记为 `status = "FAILED"` 并记录 `error_message`；同批次其余成功分镜正常落库 `status = "READY"` 与缓存指纹。用户修改该失败分镜提示词后点击重跑，其余全部命中缓存秒过。
3. **内存有界防护**：
   - `MemoryManager` 的 L1 工作笔记采用容量上限 `256` 的 LRU Map，`WorkflowSseHub` 的历史事件重放队列最多保留最近 `200` 次已完成运行并自动淘汰旧批次，长期常驻运行无 OOM 风险。

---

### 2.10 后端标准工程目录结构（与代码库严格一致）

```text
backend/src/main/java/com/clipflow/studio
├── Application.java                     # 仅保留 @SpringBootApplication
├── controller                           # ProjectController / SceneController / WorkflowRunController
├── service
│   ├── ProjectService.java
│   ├── WorkflowRunService.java
│   └── impl                             # ProjectServiceImpl / WorkflowRunServiceImpl
├── manager
│   └── FfmpegRenderManager.java         # 1080x1920 超采样防抖运镜 + ASS 字幕合成
├── workflow                             # 确定性 DAG 编排核心
│   ├── DagExecutionEngine.java          # Kahn 拓扑排序 + 项目互斥锁 + 数据感知指纹 + 取消控制
│   ├── NodeExecutor.java                # 节点执行器策略接口
│   ├── NodeExecutionContext.java        # 节点运行上下文与取消检查
│   ├── FingerprintUtils.java            # SHA-256 短指纹工具
│   ├── DefaultWorkflowTemplate.java     # 默认 7 节点画布与画风预设模板
│   ├── WorkflowSseHub.java              # 有界重放 SSE 推送中心
│   └── node                             # 7 大标准节点策略实现
│       ├── TextInputNodeExecutor.java
│       ├── ChunkNodeExecutor.java
│       ├── CharacterBibleNodeExecutor.java
│       ├── ScriptNodeExecutor.java
│       ├── StoryboardNodeExecutor.java
│       ├── MediaBatchNodeExecutor.java
│       └── ComposeNodeExecutor.java
├── agent                                # Agent、三层记忆与上下文压缩
│   ├── StructuredLlmClient.java         # 强 Schema 反序列化 + Self-Repair 重试
│   ├── MemoryManager.java               # L1/L2/L3 记忆读写 + 多角色出场解析与外貌注入
│   ├── ContextCompressor.java           # Token 预算拼装 + 串行滚动摘要 + Entity Delta
│   ├── StoryboardCriticAgent.java       # 分镜质检微 Agent
│   └── CopilotAgentService.java         # 骨架视图 + 4 原子画布工具编排
├── ai                                   # 模型网关与静态文件存储
│   ├── AiGateway.java                   # 多模态路由网关 (LLM / 生图 / TTS) + Semaphore 限流 + ffprobe
│   ├── AntigravityLocalClient.java      # 本机官方 Antigravity 文本与 image-generator 生图免 Key 桥接器
│   ├── EdgeTtsClient.java               # 微软免费真人中文神经网络多角色配音 (Edge-TTS) 封装器
│   └── LocalAssetStorage.java           # 本地资产存储与路径安全校验
├── mapper                               # MyBatis-Plus BaseMapper 接口
├── model
│   ├── entity                           # Project / CharacterBible / StoryChunk / SceneAsset / WorkflowRun
│   ├── dto                              # 请求入参 record & LlmSchemas & WorkflowGraphSchema
│   ├── vo                               # StudioVOs 响应视图对象
│   └── enums                            # NodeType / RunStatus / CameraMotion
├── config                               # MybatisPlusConfig / AuditMetaObjectHandler / JsonConfig / AiProperties ...
├── exception                            # ErrorCode / BusinessException / GlobalExceptionHandler
└── common                               # BaseResponse
```

---

### 2.11 MVP 分阶段里程碑与验收标准

| 阶段 | 核心交付物 | 验收标准（Definition of Done） |
| :--- | :--- | :--- |
| **Milestone 1：后端骨架 + 无损分片与记忆流水线** | 建库建表 + 7 个 `NodeExecutor` 策略节点 + 段落索引无损分片 + 串行滚动摘要 | 输入长篇小说，原文零丢失切分，旁白与对话镜头均准确解析 `characterKeys` 并注入角色锁定词 |
| **Milestone 2：并发媒体 + `1080×1920` FFmpeg 成片** | `AiGateway`（含 `Semaphore` 限流与 `ffprobe` 测长）+ `FfmpegRenderManager` | 并发生成 `1080×1920` 画面与配音，自动回填时长，导出音画与字幕零漂移的 `9:16` MP4 |
| **Milestone 3：Vue Flow 无限画布 + 双层增量缓存** | Vue 3 画布、SSE 实时推流、单镜传图/重绘、运行中途取消、静态画布与运行态解耦 | 运行期拖动节点保存不报 `409`；修改单镜台词后重跑，其余未改分镜 100% 命中单镜缓存不重调 |
| **Milestone 4：Copilot 导演助手闭环** | 右侧 Copilot 对话栏 + 剧集骨架引用压缩 + 局部修改重跑 | 输入“把第 1 镜改成雨夜，语气紧张一点”，自动更新第 1 镜并仅重跑该镜媒体与成片合成 |

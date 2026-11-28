# ClipFlow Studio · AI 漫剧 / 小说推文 / 科普短视频无限节点工坊

基于 **Vue 3 + Pinia + Vue Flow** 与 **Spring Boot 3 (JDK 21+) + MyBatis-Plus 3.5 + FFmpeg** 构建的一站式 AI 竖屏短视频与动态漫无限节点工作流平台。

---

## 界面预览

### 1. 无限节点工作流画布与角色/旁白切换面板
![无限节点工作流画布与角色选择面板](docs/screenshots/01-workflow-canvas.png)

### 2. 独立角色与旁白资产管理中心（正面 · 左侧 · 右侧三视图 + 在线配音试听）
![角色与旁白资产管理中心](docs/screenshots/02-asset-manager-3views.png)

### 3. 9:16 竖屏成片与分镜联播预览台
![竖屏成片与分镜联播预览](docs/screenshots/03-vertical-stage-preview.png)

---

## 核心架构亮点

- **自由编排无限节点画布（Vue Flow + 策略化 DAG 引擎）**
  - 核心工作流节点按单一职责拆分为独立 `NodeExecutor` 策略类（`TEXT_INPUT → CHUNK → CHARACTER_BIBLE / SCRIPT → STORYBOARD → MEDIA_BATCH → VIDEO_MOTION → COMPOSE`），支持 `+ 添加节点` 自由连线与多分支成片对比。
  - 基于 Kahn 拓扑排序 + `SHA-256` 数据感知缓存指纹 + SSE 实时运行状态推送，局部修改单镜后只重跑受影响下游分支。
- **独立角色与旁白资产管理中心**
  - 统一维护跨项目复用的 **「角色库」** 与 **「旁白库」**，在工作流节点与单镜卡片中随时切换选用。
  - 支持 **角色正面、左侧、右侧三视图立绘** 一键生成与分视角本地上传、大图切换预览；支持角色与旁白 **在线生成试听配音与本地音频上传播放**。
- **三层记忆（Memory）与上下文滚动压缩**
  - `L1` 短期工作窗口（上幕尾句衔接 + 导演助手近期微调指令）
  - `L2` 结构化角色记忆设定（精准匹配出场角色外貌特征与专属配音音色，纯旁白模式零人物污染）
  - `L3` 跨幕滚动摘要压缩（`ContextCompressor` 控住上下文预算并持续追踪角色剧情状态变化）
- **多出片方式热切换 + 以音定画 9:16 成片合成**
  - 支持在顶栏一键切换「阿里云百炼全动态图生视频（I2V）」、「智谱图生视频」、「本机双帧口型同步」或「零算力高清平滑运镜」。
  - JDK 虚拟线程并发生成竖屏原画、动态片段与中文多角色配音，基于 `ffprobe` 实测毫秒级配音时长驱动 FFmpeg 1080×1920 竖屏合成与字幕硬烧录。

---

## 快速启动

### 1. 启动后端（Spring Boot 3 + JDK 21+）

默认激活 `dev` 环境（自动初始化本地 H2 数据库与示例项目，无需额外数据库配置即可启动）：

```bash
cd backend
mvn spring-boot:run
```

> 如需切换至生产级 MySQL 8，请先导入 `backend/src/main/resources/schema-mysql.sql`，并设置 `SPRING_PROFILES_ACTIVE=mysql`、`DB_USERNAME`、`DB_PASSWORD`。  
> 启动后可直接点击工作台顶栏的 **「出片方式与模型管理」** 在界面内可视化配置和切换阿里云百炼、DeepSeek、SiliconFlow、本机 Antigravity 及免费 Edge-TTS 等通道。

### 2. 启动前端（Vue 3 + Vite）

```bash
cd frontend
npm install
npm run dev
```

浏览器访问 `http://localhost:5173` 即可进入工作台：
- 点击顶部 **「资产管理」** 维护全局角色三视图与旁白配音试听；
- 点击 **「+ 添加节点」** 自由编排工作流分支；
- 点击 **「运行全图」** 一键完成分段记忆、剧本改编、导演质检、并发出图配音、动态画面驱动与 9:16 竖屏成片合成。

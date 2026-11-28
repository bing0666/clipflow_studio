/**
 * 后端统一 REST 响应包装契约
 */
export interface BaseResponse<T> {
  code: number
  data: T
  message: string
}

/**
 * 无限画布支持的可插拔工作流节点类型（支持自由增删连线与多分支对比）
 */
export type WorkflowNodeType =
  | 'TEXT_INPUT'
  | 'CHUNK'
  | 'CHARACTER_BIBLE'
  | 'SCRIPT'
  | 'STORYBOARD'
  | 'MEDIA_BATCH'
  | 'VIDEO_MOTION'
  | 'BGM_MIX'
  | 'COVER_GEN'
  | 'COMPOSE'

/**
 * 画布节点内部挂载的业务配置与运行状态载荷
 */
export interface NodeDataPayload {
  /** 节点显示标题 */
  label: string
  /** 节点自定义运行配置 */
  config: Record<string, unknown>
  /** 当前运行状态 */
  status: 'IDLE' | 'RUNNING' | 'DONE' | 'FAILED'
  /** 数据感知输入指纹 */
  inputHash: string
  /** 轻量级产物引用元数据 */
  outputRef: Record<string, unknown>
  /** 节点卡片上展示的执行摘要文案 */
  summary: string
  /** 本次运行是否直接命中缓存跳过 AI 调用 */
  cached?: boolean
  /** 注入给自定义 Vue Flow 组件的业务节点类型 */
  nodeType?: WorkflowNodeType
}

/**
 * 画布单个节点序列化 DTO
 */
export interface GraphNodeDTO {
  id: string
  type: WorkflowNodeType
  position: { x: number; y: number }
  data: NodeDataPayload
}

/**
 * 画布连线序列化 DTO
 */
export interface GraphEdgeDTO {
  id: string
  source: string
  sourceHandle?: string
  target: string
  targetHandle?: string
}

/**
 * 前后端共享的完整画布拓扑 Schema
 */
export interface WorkflowGraphSchema {
  schemaVersion: string
  viewport: { x: number; y: number; zoom: number }
  nodes: GraphNodeDTO[]
  edges: GraphEdgeDTO[]
}

/**
 * 顶部项目切换下拉框摘要信息
 */
export interface ProjectSummary {
  id: string
  title: string
  category: string
  stylePreset: string
  aspectRatio: string
  finalVideoUrl?: string
  updateTime: string
}

/**
 * L2 结构化角色记忆卡（外貌锁定词与绑定音色）
 */
export interface CharacterBible {
  id: string
  charKey: string
  name: string
  aliases: string[]
  appearanceEn: string
  voiceId: string
  speechRate: number
  stateNotes?: string
  refImageUrl?: string
}

/**
 * 文本分片与 L3 跨片滚动压缩摘要
 */
export interface StoryChunk {
  id: string
  seq: number
  title: string
  rawText: string
  rollingSummary?: string
  tailExcerpt?: string
}

/**
 * 单条分镜脚本与音画资产（以音定画核心结构）
 */
export interface SceneAsset {
  id: string
  chunkId: string
  seq: number
  /** 配音说话人键（如 narrator 或 char_linfeng） */
  speakerKey: string
  /** 本镜画面出场锁脸角色键数组 */
  characterKeys: string[]
  /** 口播或对白文本 */
  narration: string
  /** 情绪标签 */
  emotion: string
  /** 生图英文提示词 */
  visualPromptEn: string
  /** 2.5D 运镜预设 */
  cameraMotion: string
  /** 分镜图 URL（闭口基础原画） */
  imageUrl?: string
  /** 角色开口说话差分帧 URL（用于 2D 漫剧语音对口型） */
  talkImageUrl?: string
  /** 云端图生视频（I2V）产出的单镜全动态视频片段 URL */
  videoClipUrl?: string
  /** TTS 配音音频 URL */
  audioUrl?: string
  /** TTS 真实毫秒时长 */
  durationMs: number
  /** 分镜资产状态 */
  status: string
  /** 单镜异常或敏感词拦截原因 */
  errorMessage?: string
}

/**
 * 工作流单次运行批次记录
 */
export interface WorkflowRun {
  id: string
  projectId: string
  triggerNodeId?: string
  status: 'PENDING' | 'RUNNING' | 'SUCCESS' | 'FAILED' | 'CANCELED'
  tokenUsage: number
  errorMessage?: string
  startTime?: string
  endTime?: string
}

/**
 * 项目全量详情响应体
 */
export interface ProjectDetail {
  id: string
  title: string
  category: string
  stylePreset: string
  stylePromptEn: string
  aspectRatio: string
  sourceText: string
  graphJson: string
  finalVideoUrl?: string
  version: number
  characters: CharacterBible[]
  chunks: StoryChunk[]
  scenes: SceneAsset[]
  latestRun?: WorkflowRun
}

/**
 * 右侧 Copilot 自然语言对话指令响应体
 */
export interface CopilotResponse {
  reply: string
  executedActions: string[]
  triggeredRunId?: string
}

/**
 * 单套出片方式的四维模型独立配置档案（后台管理中心）
 */
export interface AiModeProfile {
  modeId: string
  modeName: string
  description: string
  llmProvider: string
  llmBaseUrl: string
  llmApiKey: string
  llmModel: string
  imageProvider: string
  imageBaseUrl: string
  imageApiKey: string
  imageModel: string
  videoMode: 'local_lipsync' | 'cloud_i2v'
  videoProvider: string
  videoBaseUrl: string
  videoApiKey: string
  videoModel: string
  videoResolution: string
  videoDurationSec: number
  ttsProvider: string
  ttsBaseUrl: string
  ttsApiKey: string
  defaultVoice: string
}

/**
 * 全局资产库中的单个可复用旁白音色资产或角色形象资产（含角色三视图与配音试听音频）
 */
export interface StudioAsset {
  assetKey: string
  assetType: 'NARRATOR' | 'CHARACTER'
  name: string
  aliases: string[]
  appearance: string
  styleNote: string
  voiceId: string
  speechRate: number
  avatarUrl: string
  frontImageUrl?: string
  leftImageUrl?: string
  rightImageUrl?: string
  sampleAudioUrl?: string
  sampleText?: string
}

/**
 * 资产配音试听生成响应体
 */
export interface VoicePreviewResponse {
  audioUrl: string
  durationMs: number
  sampleText: string
  assets: StudioAsset[]
}

/**
 * 后台模型与方式管理中心状态响应体
 */
export interface AiModeStoreState {
  activeModeId: string
  profiles: AiModeProfile[]
}

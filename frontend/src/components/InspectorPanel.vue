<script setup lang="ts">
import { ref, computed } from 'vue'
import {
  SlidersHorizontal,
  Smartphone,
  Bot,
  Save,
  RefreshCw,
  Upload,
  Volume2,
  Send,
  Sparkles,
  Play,
  Square,
  Users,
  Check
} from 'lucide-vue-next'
import { useStudioStore } from '../stores/studioStore'
import StagePreview from './StagePreview.vue'
import type { SceneAsset, StudioAsset, WorkflowNodeType } from '../types/studio'

const store = useStudioStore()
const copilotInput = ref('')
const busySceneId = ref<string | null>(null)
const bindingBusy = ref(false)

const activeNodeType = computed<WorkflowNodeType>(
  () => store.selectedNode?.data?.nodeType || 'TEXT_INPUT'
)

const nodeTypeLabelMap: Record<WorkflowNodeType, string> = {
  TEXT_INPUT: '输入起点',
  CHUNK: '分段与剧情记忆',
  CHARACTER_BIBLE: '角色与旁白选择',
  SCRIPT: '剧本台词',
  STORYBOARD: '导演质检',
  MEDIA_BATCH: '生图与配音',
  VIDEO_MOTION: '动态画面驱动',
  BGM_MIX: '配乐',
  COVER_GEN: '封面',
  COMPOSE: '成片合成'
}

const styleOptions = [
  { value: 'anime_cel', label: '日漫清新画风' },
  { value: 'guofeng_ink', label: '唯美国风插画' },
  { value: 'cyberpunk', label: '都市霓虹夜景' },
  { value: 'science_flat', label: '现代科普插画' }
]

const motionOptions = [
  { value: 'zoom_in', label: '缓慢推进' },
  { value: 'zoom_out', label: '缓慢拉远' },
  { value: 'pan_left', label: '向左平移' },
  { value: 'pan_right', label: '向右平移' },
  { value: 'static', label: '静止定格' }
]

const emotionOptions = [
  { value: 'calm', label: '平静自然' },
  { value: 'tense', label: '紧张悬疑' },
  { value: 'excited', label: '热血激动' },
  { value: 'angry', label: '愤怒冲突' }
]

const voiceLabelMap: Record<string, string> = {
  'zh-CN-YunxiNeural': '云希男声',
  'zh-CN-YunjianNeural': '云健男声',
  'zh-CN-YunyangNeural': '云扬男声',
  'zh-CN-XiaoxiaoNeural': '晓晓女声',
  'zh-CN-XiaoyiNeural': '晓伊女声'
}

// 全局资产库中的旁白与角色分类列表
const narratorLibrary = computed(() =>
  store.assetLibrary.filter((a) => a.assetType === 'NARRATOR')
)
const characterLibrary = computed(() =>
  store.assetLibrary.filter((a) => a.assetType === 'CHARACTER')
)

// 当前项目正在使用的默认旁白资产 Key（记录在 narrator 行的 stateNotes 中）
const activeNarratorKey = computed(() => {
  const narRow = store.activeProject?.characters.find((c) => c.charKey === 'narrator')
  if (narRow?.stateNotes && narRow.stateNotes.startsWith('narrator_')) {
    return narRow.stateNotes
  }
  return narratorLibrary.value[0]?.assetKey || 'narrator_yunxi'
})

const activeNarratorAsset = computed(() =>
  narratorLibrary.value.find((n) => n.assetKey === activeNarratorKey.value) || null
)

const playingAssetKey = ref<string | null>(null)
let inlineAudio: HTMLAudioElement | null = null

async function toggleInlineAssetAudio(asset: StudioAsset | null) {
  if (!asset) return
  if (playingAssetKey.value === asset.assetKey) {
    inlineAudio?.pause()
    inlineAudio = null
    playingAssetKey.value = null
    return
  }
  inlineAudio?.pause()
  inlineAudio = null

  let url = asset.sampleAudioUrl
  if (!url) {
    playingAssetKey.value = asset.assetKey
    try {
      const res = await store.previewLibraryVoice({
        assetKey: asset.assetKey,
        assetType: asset.assetType,
        name: asset.name,
        voiceId: asset.voiceId,
        speechRate: asset.speechRate,
        sampleText: asset.sampleText
      })
      url = res.audioUrl
    } catch {
      playingAssetKey.value = null
      return
    }
  }
  if (!url) return
  playingAssetKey.value = asset.assetKey
  inlineAudio = new Audio(url)
  inlineAudio.onended = () => {
    if (playingAssetKey.value === asset.assetKey) playingAssetKey.value = null
  }
  inlineAudio.onerror = () => {
    playingAssetKey.value = null
  }
  inlineAudio.play().catch(() => {
    playingAssetKey.value = null
  })
}

// 当前项目已勾选启用的参演角色 Key 集合
const activeCharacterKeys = computed(() =>
  (store.activeProject?.characters || [])
    .filter((c) => c.charKey !== 'narrator')
    .map((c) => c.charKey)
)

// 当前项目某角色在剧情中累积的状态记忆映射
const projectCharStateMap = computed(() => {
  const map: Record<string, string> = {}
  for (const c of store.activeProject?.characters || []) {
    if (c.charKey !== 'narrator' && c.stateNotes) {
      map[c.charKey] = c.stateNotes
    }
  }
  return map
})

// 分镜说话人下拉框可选项（包含默认旁白、其余旁白资产与本项目已启用参演角色）
const sceneSpeakerOptions = computed(() => {
  const narRow = store.activeProject?.characters.find((c) => c.charKey === 'narrator')
  const defaultNarName = narRow?.name || '默认旁白'
  const opts: Array<{ value: string; label: string }> = [
    { value: 'narrator', label: `旁白 · ${defaultNarName}` }
  ]
  for (const c of store.activeProject?.characters || []) {
    if (c.charKey !== 'narrator') {
      opts.push({ value: c.charKey, label: `角色 · ${c.name}` })
    }
  }
  for (const n of narratorLibrary.value) {
    if (n.assetKey !== activeNarratorKey.value) {
      opts.push({ value: n.assetKey, label: `旁白 · ${n.name}` })
    }
  }
  return opts
})

const hasLegacyEnglishPrompts = computed(() => {
  const scenes = store.activeProject?.scenes || []
  return scenes.some((s) => /[a-zA-Z]{5,}/.test(s.visualPromptEn || ''))
})

function formatSceneError(raw?: string): string {
  if (!raw) return ''
  if (raw.includes('429') || raw.includes('RateQuota') || raw.includes('rate limit')) {
    return '请求太密集触发了平台限流，点击本镜右上角「重绘」即可恢复'
  }
  if (raw.includes('Model not exist') || raw.includes('model_not_found')) {
    return '模型名称不存在，请在顶部模型管理中核对模型名称'
  }
  return raw.replace(/\{.*\}$/s, '').trim() || '生成异常，请点击「重绘」重试'
}

async function handleChangeDefaultNarrator(nextNarratorKey: string) {
  bindingBusy.value = true
  try {
    await store.bindProjectAssets(nextNarratorKey, activeCharacterKeys.value)
  } finally {
    bindingBusy.value = false
  }
}

async function handleToggleProjectCharacter(charAssetKey: string) {
  bindingBusy.value = true
  try {
    const cur = [...activeCharacterKeys.value]
    const idx = cur.indexOf(charAssetKey)
    if (idx >= 0) {
      cur.splice(idx, 1)
    } else {
      cur.push(charAssetKey)
    }
    await store.bindProjectAssets(activeNarratorKey.value, cur)
  } finally {
    bindingBusy.value = false
  }
}

async function saveSourceAndStyle() {
  await store.saveCurrentGraph()
}

async function saveScene(s: SceneAsset) {
  busySceneId.value = s.id
  try {
    await store.updateScene(s.id, {
      speakerKey: s.speakerKey,
      characterKeys: s.characterKeys || [],
      narration: s.narration,
      emotion: s.emotion || 'calm',
      visualPromptEn: s.visualPromptEn,
      cameraMotion: s.cameraMotion || 'zoom_in'
    })
  } finally {
    busySceneId.value = null
  }
}

function toggleSceneCharacter(s: SceneAsset, charKey: string) {
  const list = Array.isArray(s.characterKeys) ? [...s.characterKeys] : []
  const idx = list.indexOf(charKey)
  if (idx >= 0) {
    list.splice(idx, 1)
  } else {
    list.push(charKey)
  }
  s.characterKeys = list
}

async function handleUploadImage(sceneId: string, evt: Event) {
  const input = evt.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  busySceneId.value = sceneId
  try {
    await store.uploadSceneImage(sceneId, file)
  } catch (err) {
    store.toastMessage = (err as Error).message
    store.toastType = 'error'
  } finally {
    busySceneId.value = null
    input.value = ''
  }
}

async function regenImg(sceneId: string) {
  busySceneId.value = sceneId
  try {
    await store.regenSceneImage(sceneId)
  } finally {
    busySceneId.value = null
  }
}

async function regenTts(sceneId: string) {
  busySceneId.value = sceneId
  try {
    await store.regenSceneTts(sceneId)
  } finally {
    busySceneId.value = null
  }
}

async function submitCopilot() {
  if (!copilotInput.value.trim()) return
  const text = copilotInput.value
  copilotInput.value = ''
  await store.sendCopilot(text)
}

function setNodeConfig(key: string, value: unknown) {
  const cur = store.selectedNode
  if (!cur?.data) return
  cur.data.config = { ...(cur.data.config || {}), [key]: value }
  store.nodes = [...store.nodes]
}

async function saveAndRunCurrentNode() {
  if (!store.selectedNode) return
  await store.runWorkflow(store.selectedNode.id, false)
}

function switchPreviewVideo(url: string) {
  if (!url || !store.activeProject) return
  store.activeProject.finalVideoUrl = url
  store.inspectorTab = 'preview'
}
</script>

<template>
  <aside class="inspector">
    <div class="tabs-shell">
      <div class="tabs-track">
        <button
          class="tab-btn"
          :class="{ active: store.inspectorTab === 'inspector' }"
          @click="store.inspectorTab = 'inspector'"
        >
          <SlidersHorizontal :size="13" />
          <span>节点编辑</span>
        </button>
        <button
          class="tab-btn"
          :class="{ active: store.inspectorTab === 'preview' }"
          @click="store.inspectorTab = 'preview'"
        >
          <Smartphone :size="13" />
          <span>视频预览</span>
        </button>
        <button
          class="tab-btn"
          :class="{ active: store.inspectorTab === 'copilot' }"
          @click="store.inspectorTab = 'copilot'"
        >
          <Bot :size="13" />
          <span>导演助手</span>
        </button>
      </div>
    </div>

    <div class="panel-body">
      <!-- 页签 1：节点检查与切换选择 -->
      <template v-if="store.inspectorTab === 'inspector' && store.activeProject">
        <div class="section-head">
          <h4>{{ store.selectedNode?.data?.label || '节点编辑' }}</h4>
          <span class="type-tag">{{ nodeTypeLabelMap[activeNodeType] || '工作流节点' }}</span>
        </div>

        <!-- 1. 原始文案与画风 -->
        <div v-if="activeNodeType === 'TEXT_INPUT'" class="form-stack">
          <label class="field">
            <span>全局画风预设</span>
            <select v-model="store.activeProject.stylePreset">
              <option v-for="opt in styleOptions" :key="opt.value" :value="opt.value">
                {{ opt.label }}
              </option>
            </select>
          </label>
          <label class="field">
            <div class="field-label-row">
              <span>原始文案正文</span>
              <span class="char-counter">{{ store.activeProject.sourceText?.length || 0 }} 字</span>
            </div>
            <textarea
              v-model="store.activeProject.sourceText"
              rows="12"
              placeholder="粘贴小说故事、科普文案或旁白解说..."
            />
          </label>
          <button class="btn btn-primary" :disabled="store.isSaving" @click="saveSourceAndStyle">
            <Save :size="13" /> 保存文案与画风
          </button>
        </div>

        <!-- 2. 智能分段与跨幕剧情记忆 -->
        <div v-else-if="activeNodeType === 'CHUNK'" class="card-list">
          <p v-if="!store.activeProject.chunks.length" class="empty-tip">
            尚未生成分段记忆，请点击顶部「运行全图」或节点上的「重跑下游」。
          </p>
          <div v-for="ch in store.activeProject.chunks" :key="ch.id" class="info-card">
            <div class="card-title">
              <div class="title-left">
                <span class="seq-badge">第 {{ ch.seq }} 幕</span>
                <span class="title-main">{{ ch.title }}</span>
              </div>
              <span class="subtle-meta">{{ ch.rawText.length }} 字</span>
            </div>
            <p class="card-text">{{ ch.rawText }}</p>
            <div class="summary-box">
              <span class="summary-label">跨幕滚动剧情记忆</span>
              <p>{{ ch.rollingSummary || '无' }}</p>
            </div>
          </div>
        </div>

        <!-- 3. 角色与旁白选择节点（从全局资产管理库切换选用！） -->
        <div v-else-if="activeNodeType === 'CHARACTER_BIBLE'" class="form-stack">
          <div class="asset-entry-bar">
            <span>从资产库为当前项目切换旁白与参演角色</span>
            <button type="button" class="btn btn-sm btn-primary" @click="store.showAssetModal = true">
              <Users :size="12" /> 管理资产库
            </button>
          </div>

          <!-- 选择默认旁白资产（可直接试听旁白音频） -->
          <div class="field">
            <div class="field-label-row">
              <span>当前项目默认旁白（单选切换）</span>
              <button
                v-if="activeNarratorAsset"
                type="button"
                class="inline-audio-pill"
                :class="{ playing: playingAssetKey === activeNarratorAsset.assetKey }"
                @click="toggleInlineAssetAudio(activeNarratorAsset)"
              >
                <Square v-if="playingAssetKey === activeNarratorAsset.assetKey" :size="10" />
                <Volume2 v-else :size="11" />
                <span>{{ playingAssetKey === activeNarratorAsset.assetKey ? '停止试听' : '试听旁白' }}</span>
              </button>
            </div>
            <select
              :value="activeNarratorKey"
              :disabled="bindingBusy"
              @change="handleChangeDefaultNarrator(($event.target as HTMLSelectElement).value)"
            >
              <option v-for="nar in narratorLibrary" :key="nar.assetKey" :value="nar.assetKey">
                {{ nar.name }}（{{ voiceLabelMap[nar.voiceId] || '中文配音' }} · {{ nar.speechRate }}倍速）
              </option>
            </select>
            <audio
              v-if="activeNarratorAsset?.sampleAudioUrl"
              :src="activeNarratorAsset.sampleAudioUrl"
              controls
              preload="metadata"
              class="mini-audio"
            />
          </div>

          <!-- 勾选参演角色资产（直接展示角色正面/左侧/右侧三视图与配音试听） -->
          <div class="field">
            <div class="field-label-row">
              <span>参演角色选择（点击勾选启用）</span>
              <span class="char-counter">已选 {{ activeCharacterKeys.length }} 人</span>
            </div>

            <div v-if="!characterLibrary.length" class="empty-tip">
              资产库暂无角色，可点击右上角「管理资产库」新增角色。
            </div>

            <div class="select-card-list">
              <div
                v-for="ch in characterLibrary"
                :key="ch.assetKey"
                class="select-char-card"
                :class="{ selected: activeCharacterKeys.includes(ch.assetKey) }"
                @click="!bindingBusy && handleToggleProjectCharacter(ch.assetKey)"
              >
                <div class="card-title">
                  <div class="title-left">
                    <img
                      v-if="ch.frontImageUrl || ch.avatarUrl"
                      :src="ch.frontImageUrl || ch.avatarUrl"
                      class="char-avatar-img"
                      alt=""
                    />
                    <span v-else class="char-avatar">{{ ch.name.slice(0, 1) }}</span>
                    <div class="char-info-col">
                      <span class="title-main">{{ ch.name }}</span>
                      <span class="subtle-meta">{{ voiceLabelMap[ch.voiceId] || '专属配音' }} · {{ ch.speechRate }}倍速</span>
                    </div>
                  </div>
                  <div class="card-right-tools">
                    <button
                      type="button"
                      class="inline-audio-pill"
                      :class="{ playing: playingAssetKey === ch.assetKey }"
                      title="试听该角色专属配音"
                      @click.stop="toggleInlineAssetAudio(ch)"
                    >
                      <Square v-if="playingAssetKey === ch.assetKey" :size="10" />
                      <Volume2 v-else :size="11" />
                      <span>{{ playingAssetKey === ch.assetKey ? '停止' : '试听' }}</span>
                    </button>
                    <span class="check-pill" :class="{ on: activeCharacterKeys.includes(ch.assetKey) }">
                      <Check v-if="activeCharacterKeys.includes(ch.assetKey)" :size="11" />
                      {{ activeCharacterKeys.includes(ch.assetKey) ? '已启用' : '未启用' }}
                    </span>
                  </div>
                </div>

                <!-- 角色正面/左侧/右侧三视图缩略展示栏 -->
                <div
                  v-if="ch.frontImageUrl || ch.avatarUrl || ch.leftImageUrl || ch.rightImageUrl"
                  class="char-three-views"
                >
                  <div class="mini-view-box">
                    <img v-if="ch.frontImageUrl || ch.avatarUrl" :src="ch.frontImageUrl || ch.avatarUrl" alt="正面" />
                    <span v-else class="mini-view-empty">无正面</span>
                    <em class="mini-view-tag">正面</em>
                  </div>
                  <div class="mini-view-box">
                    <img v-if="ch.leftImageUrl" :src="ch.leftImageUrl" alt="左侧" />
                    <span v-else class="mini-view-empty">无左侧</span>
                    <em class="mini-view-tag">左侧</em>
                  </div>
                  <div class="mini-view-box">
                    <img v-if="ch.rightImageUrl" :src="ch.rightImageUrl" alt="右侧" />
                    <span v-else class="mini-view-empty">无右侧</span>
                    <em class="mini-view-tag">右侧</em>
                  </div>
                </div>

                <p v-if="ch.appearance" class="appearance-preview">{{ ch.appearance }}</p>

                <div v-if="activeCharacterKeys.includes(ch.assetKey) && projectCharStateMap[ch.assetKey]" class="state-pill">
                  <span class="state-dot" />
                  <span>本剧状态记忆：{{ projectCharStateMap[ch.assetKey] }}</span>
                </div>
              </div>
            </div>

            <div v-if="activeCharacterKeys.length === 0" class="pure-narrator-tip">
              当前未勾选任何角色（纯旁白模式），适合美食、风景、科普解说，画面不会带入固定人物。
            </div>
          </div>
        </div>

        <!-- 4. 动态画面驱动节点 -->
        <div v-else-if="activeNodeType === 'VIDEO_MOTION' && store.selectedNode" class="form-stack">
          <div class="info-card">
            <p class="card-text">
              独立控制本分支画面的动态生成方式：可先在上游检查满意首帧原画后，再按需生成全动态视频或零成本口型同步。
            </p>
          </div>
          <label class="field">
            <span>画面动态驱动方式</span>
            <select
              :value="store.selectedNode.data?.config?.motionEngine || 'auto'"
              @change="setNodeConfig('motionEngine', ($event.target as HTMLSelectElement).value)"
            >
              <option value="auto">跟随顶部全局生效方式（推荐）</option>
              <option value="cloud_i2v">强制图生视频全动态（手势/眼神/头发全动）</option>
              <option value="local_lipsync">强制本机双帧语音对口型（零费用）</option>
              <option value="static_kenburns">纯静态超采样推拉运镜（零视频算力）</option>
            </select>
          </label>
          <div class="btn-dual">
            <button class="btn" :disabled="store.isSaving" @click="store.saveCurrentGraph()">
              <Save :size="13" /> 保存节点配置
            </button>
            <button class="btn btn-primary" :disabled="store.isRunning" @click="saveAndRunCurrentNode">
              <Play :size="13" /> 保存并运行下游
            </button>
          </div>
        </div>

        <!-- 5. 剧本 / 导演质检 / 生图配音 / 成片合成：支持逐镜切换说话人与出场角色 -->
        <div v-else class="card-list">
          <div
            v-if="activeNodeType === 'COMPOSE' && store.selectedNode?.data?.outputRef?.videoUrl"
            class="info-card"
            style="display: flex; flex-direction: row; align-items: center; justify-content: space-between; gap: 8px"
          >
            <span style="font-size: 12px; color: #cbd5e1">当前导出节点已生成独立成片</span>
            <button
              class="btn btn-sm btn-primary"
              @click="switchPreviewVideo(String(store.selectedNode.data.outputRef.videoUrl))"
            >
              <Play :size="11" /> 预览此分支成片
            </button>
          </div>

          <div v-if="hasLegacyEnglishPrompts" class="upgrade-hint">
            <span>检测到旧版残留英文画面描述，点击右侧即可重新生成纯中文分镜。</span>
            <button
              type="button"
              class="btn btn-sm btn-primary"
              :disabled="store.isRunning"
              @click="store.runWorkflow('node_chunk', true)"
            >
              刷新中文分镜
            </button>
          </div>

          <p v-if="!store.activeProject.scenes.length" class="empty-tip">
            尚未生成分镜资产，请点击顶部「运行全图」。
          </p>

          <div v-for="s in store.activeProject.scenes" :key="s.id" class="info-card scene-card">
            <div class="card-title">
              <div class="title-left">
                <span class="seq-badge">第 {{ s.seq }} 镜</span>
                <select v-model="s.speakerKey" class="speaker-select" title="切换本镜配音说话人">
                  <option v-for="sp in sceneSpeakerOptions" :key="sp.value" :value="sp.value">
                    {{ sp.label }}
                  </option>
                </select>
                <span class="dur-chip">{{ (s.durationMs / 1000).toFixed(1) }} 秒</span>
              </div>
              <div class="btn-row">
                <button class="btn btn-sm icon-act" :disabled="busySceneId === s.id" title="保存分镜修改" @click="saveScene(s)">
                  <Save :size="11" />
                </button>
                <button class="btn btn-sm icon-act" :disabled="busySceneId === s.id" title="单镜重新生图" @click="regenImg(s.id)">
                  <RefreshCw :size="11" />
                </button>
                <label class="btn btn-sm icon-act" style="cursor: pointer" title="上传本地图片替换">
                  <Upload :size="11" />
                  <input
                    type="file"
                    accept="image/png,image/jpeg,image/webp"
                    style="display: none"
                    :disabled="busySceneId === s.id"
                    @change="handleUploadImage(s.id, $event)"
                  />
                </label>
                <button class="btn btn-sm icon-act" :disabled="busySceneId === s.id" title="重新合成配音" @click="regenTts(s.id)">
                  <Volume2 :size="11" />
                </button>
              </div>
            </div>

            <div v-if="s.errorMessage" class="error-banner">
              {{ formatSceneError(s.errorMessage) }}
            </div>

            <!-- 画面出场角色切换（仅当本项目勾选启用了角色时展示） -->
            <div
              v-if="store.activeProject.characters.some((item) => item.charKey !== 'narrator')"
              class="lock-row"
            >
              <span class="lock-label">本镜出场角色</span>
              <button
                v-for="ch in store.activeProject.characters.filter((item) => item.charKey !== 'narrator')"
                :key="ch.charKey"
                type="button"
                class="lock-chip"
                :class="{ active: s.characterKeys?.includes(ch.charKey) }"
                title="点击切换本镜画面出场角色"
                @click="toggleSceneCharacter(s, ch.charKey)"
              >
                {{ s.characterKeys?.includes(ch.charKey) ? '✓ ' : '+ ' }}{{ ch.name }}
              </button>
            </div>

            <div class="scene-edit-grid">
              <img v-if="s.imageUrl" :src="s.imageUrl" class="edit-thumb" alt="" />
              <div v-else class="edit-thumb empty-thumb">待生图</div>

              <div class="edit-fields">
                <textarea v-model="s.narration" rows="2" placeholder="输入旁白或角色对白..." />
                <div class="two-col">
                  <select v-model="s.cameraMotion">
                    <option v-for="m in motionOptions" :key="m.value" :value="m.value">{{ m.label }}</option>
                  </select>
                  <select v-model="s.emotion">
                    <option v-for="em in emotionOptions" :key="em.value" :value="em.value">{{ em.label }}</option>
                  </select>
                </div>
              </div>
            </div>

            <label class="field">
              <span>画面内容描述</span>
              <textarea
                v-model="s.visualPromptEn"
                rows="2"
                placeholder="用中文描述本镜画面（如：特写镜头，金黄蛋液倒入热锅泛起油花）"
              />
            </label>

            <audio v-if="s.audioUrl" :src="s.audioUrl" controls class="mini-audio" />
          </div>
        </div>
      </template>

      <!-- 页签 2：竖屏视频预览 -->
      <StagePreview v-else-if="store.inspectorTab === 'preview'" />

      <!-- 页签 3：导演助手对话 -->
      <div v-else-if="store.inspectorTab === 'copilot'" class="copilot-wrap">
        <div class="chat-list">
          <div
            v-for="(msg, idx) in store.copilotMessages"
            :key="idx"
            class="chat-bubble"
            :class="msg.role"
          >
            <div class="bubble-meta">
              <span v-if="msg.role === 'assistant'" class="bot-badge"><Sparkles :size="10" /></span>
              <span>{{ msg.role === 'assistant' ? '导演助手' : '你' }}</span>
              <span class="meta-dot">·</span>
              <span>{{ msg.time }}</span>
            </div>
            <p class="bubble-text">{{ msg.text }}</p>
            <div v-if="msg.actions?.length" class="action-list">
              <span v-for="(act, i) in msg.actions" :key="i" class="action-pill">✓ {{ act }}</span>
            </div>
          </div>
        </div>

        <div class="copilot-footer">
          <div class="quick-prompts">
            <button class="chip-prompt" @click="copilotInput = '把第1镜改成雨夜特写，语气紧张一点'">
              第1镜改雨夜特写
            </button>
            <button class="chip-prompt" @click="copilotInput = '把第2镜运镜改成拉远，光影更有层次感'">
              第2镜改拉远镜头
            </button>
          </div>

          <div class="chat-input-box">
            <input
              v-model="copilotInput"
              placeholder="输入自然语言修改分镜并自动局部重跑..."
              @keyup.enter="submitCopilot"
            />
            <button
              class="send-btn"
              :disabled="store.isRunning || !copilotInput.trim()"
              @click="submitCopilot"
            >
              <Send :size="13" />
            </button>
          </div>
        </div>
      </div>
    </div>
  </aside>
</template>

<style scoped>
.inspector {
  width: clamp(316px, 30%, 388px);
  max-width: 42%;
  height: 100%;
  background: var(--bg-panel);
  border-left: 1px solid var(--border-subtle);
  display: flex;
  flex-direction: column;
  flex-shrink: 0;
  min-width: 0;
  z-index: 20;
}

.tabs-shell {
  padding: 9px 12px;
  border-bottom: 1px solid var(--border-subtle);
  background: rgba(8, 13, 24, 0.45);
}

.tabs-track {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  padding: 3px;
  gap: 3px;
  border-radius: 9px;
  background: #060a14;
  border: 1px solid rgba(148, 163, 184, 0.1);
}

.tab-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 29px;
  border-radius: 6.5px;
  border: none;
  background: transparent;
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}

.tab-btn:hover:not(.active) {
  color: #e2e8f0;
}

.tab-btn.active {
  background: linear-gradient(180deg, #1b2642 0%, #141d34 100%);
  color: #ffffff;
  font-weight: 600;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.4);
}

.panel-body {
  flex: 1;
  overflow-y: auto;
  padding: 13px;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
  padding-bottom: 9px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.09);
}

.section-head h4 {
  font-size: 13.5px;
  font-weight: 600;
  color: #f8fafc;
  margin: 0;
}

.type-tag {
  font-size: 10.5px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 5px;
  background: rgba(99, 102, 241, 0.15);
  border: 1px solid rgba(99, 102, 241, 0.28);
  color: #a5b4fc;
}

.form-stack,
.card-list {
  display: flex;
  flex-direction: column;
  gap: 11px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.field > span,
.field-label-row {
  font-size: 11.5px;
  font-weight: 500;
  color: var(--text-secondary);
}

.field-label-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.char-counter {
  font-size: 10.5px;
  color: var(--text-muted);
}

.asset-entry-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 9px 11px;
  border-radius: 10px;
  background: rgba(245, 158, 11, 0.11);
  border: 1px solid rgba(245, 158, 11, 0.28);
  font-size: 11.5px;
  color: #fde68a;
}

.select-card-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.select-char-card {
  padding: 10px 11px;
  border-radius: 11px;
  border: 1px solid rgba(148, 163, 184, 0.16);
  background: rgba(15, 23, 42, 0.6);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 7px;
  transition: all 0.15s ease;
}

.select-char-card:hover {
  border-color: rgba(245, 158, 11, 0.42);
}

.select-char-card.selected {
  border-color: rgba(245, 158, 11, 0.7);
  background: rgba(120, 53, 15, 0.2);
}

.char-info-col {
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.check-pill {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 10.5px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 99px;
  background: rgba(148, 163, 184, 0.14);
  color: #94a3b8;
}

.check-pill.on {
  background: rgba(16, 185, 129, 0.2);
  color: #34d399;
}

.card-right-tools {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  flex-shrink: 0;
}

.inline-audio-pill {
  height: 22px;
  padding: 0 7px;
  border-radius: 99px;
  border: 1px solid rgba(129, 140, 248, 0.36);
  background: rgba(30, 41, 72, 0.7);
  color: #c7d2fe;
  font-size: 10.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  cursor: pointer;
}

.inline-audio-pill:hover {
  border-color: #818cf8;
  color: #fff;
}

.inline-audio-pill.playing {
  background: rgba(99, 102, 241, 0.35);
  border-color: #818cf8;
  color: #fff;
}

.char-three-views {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
}

.mini-view-box {
  position: relative;
  height: 86px;
  border-radius: 7px;
  background: #141c2f;
  border: 1px solid rgba(148, 163, 184, 0.16);
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
}

.mini-view-box img {
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.mini-view-empty {
  font-size: 10px;
  color: #64748b;
}

.mini-view-tag {
  position: absolute;
  bottom: 3px;
  right: 4px;
  font-style: normal;
  font-size: 9.5px;
  padding: 0.5px 4px;
  border-radius: 4px;
  background: rgba(8, 13, 25, 0.78);
  color: #cbd5e1;
}

.appearance-preview {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.45;
  color: #cbd5e1;
}

.pure-narrator-tip {
  padding: 9px 11px;
  border-radius: 9px;
  background: rgba(15, 23, 42, 0.65);
  border: 1px dashed rgba(148, 163, 184, 0.24);
  font-size: 11.5px;
  line-height: 1.48;
  color: #94a3b8;
}

.upgrade-hint {
  padding: 9px 11px;
  border-radius: 9px;
  background: rgba(99, 102, 241, 0.14);
  border: 1px solid rgba(129, 140, 248, 0.35);
  color: #e0e7ff;
  font-size: 11.5px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.empty-tip {
  text-align: center;
  padding: 26px 12px;
  font-size: 12px;
  color: var(--text-secondary);
}

.info-card {
  background: linear-gradient(180deg, rgba(20, 29, 51, 0.85) 0%, rgba(15, 22, 40, 0.9) 100%);
  border: 1px solid var(--border-subtle);
  border-radius: 11px;
  padding: 11px;
  display: flex;
  flex-direction: column;
  gap: 9px;
}

.card-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.title-left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.title-main {
  font-size: 13px;
  font-weight: 600;
  color: #f1f5f9;
}

.subtle-meta {
  font-size: 10.5px;
  color: var(--text-muted);
}

.card-text {
  font-size: 12px;
  line-height: 1.55;
  color: #cbd5e1;
  margin: 0;
}

.summary-box {
  padding: 8px 10px;
  border-radius: 8px;
  background: rgba(8, 13, 24, 0.6);
  border: 1px solid rgba(168, 85, 247, 0.24);
}

.summary-label {
  display: block;
  font-size: 10.5px;
  font-weight: 600;
  color: #d8b4fe;
  margin-bottom: 4px;
}

.summary-box p {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.5;
  color: #e2e8f0;
}

.char-avatar,
.char-avatar-img {
  width: 28px;
  height: 28px;
  border-radius: 7px;
  flex-shrink: 0;
  object-fit: cover;
}

.char-avatar {
  background: linear-gradient(135deg, rgba(245, 158, 11, 0.28), rgba(236, 72, 153, 0.25));
  border: 1px solid rgba(245, 158, 11, 0.4);
  color: #fde68a;
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.state-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 9px;
  border-radius: 7px;
  background: rgba(245, 158, 11, 0.12);
  border: 1px solid rgba(245, 158, 11, 0.25);
  font-size: 11px;
  color: #fde68a;
}

.state-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #f59e0b;
  flex-shrink: 0;
}

.btn-dual {
  display: grid;
  grid-template-columns: 1fr 1.2fr;
  gap: 8px;
}

.seq-badge {
  font-size: 10.5px;
  font-weight: 700;
  padding: 2px 6px;
  border-radius: 5px;
  background: rgba(99, 102, 241, 0.2);
  color: #c7d2fe;
  flex-shrink: 0;
}

.speaker-select {
  height: 24px;
  padding: 0 6px;
  font-size: 11px;
  border-radius: 5px;
  max-width: 138px;
}

.dur-chip {
  font-size: 10.5px;
  color: #34d399;
  flex-shrink: 0;
}

.btn-row {
  display: flex;
  gap: 4px;
  flex-shrink: 0;
}

.icon-act {
  width: 25px;
  height: 25px;
  padding: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.error-banner {
  padding: 7px 10px;
  border-radius: 8px;
  background: rgba(244, 63, 94, 0.14);
  border: 1px solid rgba(244, 63, 94, 0.35);
  color: #fda4af;
  font-size: 11.5px;
  line-height: 1.45;
}

.lock-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.lock-label {
  font-size: 10.5px;
  color: var(--text-muted);
}

.lock-chip {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid rgba(148, 163, 184, 0.2);
  background: rgba(15, 23, 42, 0.65);
  color: #94a3b8;
  cursor: pointer;
}

.lock-chip.active {
  border-color: rgba(245, 158, 11, 0.55);
  background: rgba(245, 158, 11, 0.18);
  color: #fde68a;
  font-weight: 600;
}

.scene-edit-grid {
  display: grid;
  grid-template-columns: 72px 1fr;
  gap: 9px;
  align-items: start;
}

.edit-thumb {
  width: 72px;
  aspect-ratio: 9 / 16;
  object-fit: cover;
  border-radius: 7px;
  border: 1px solid rgba(148, 163, 184, 0.22);
  background: #070b15;
}

.empty-thumb {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  color: #64748b;
}

.edit-fields {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.two-col {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.mini-audio {
  width: 100%;
  height: 32px;
}

.copilot-wrap {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.chat-list {
  flex: 1;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 9px;
}

.chat-bubble {
  padding: 10px 11px;
  border-radius: 11px;
  background: rgba(15, 23, 42, 0.8);
  border: 1px solid rgba(148, 163, 184, 0.15);
}

.chat-bubble.user {
  background: rgba(99, 102, 241, 0.18);
  border-color: rgba(99, 102, 241, 0.35);
}

.bubble-meta {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 10.5px;
  color: var(--text-muted);
  margin-bottom: 5px;
}

.bot-badge {
  color: #818cf8;
  display: inline-flex;
}

.bubble-text {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
  color: #e2e8f0;
}

.action-list {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 7px;
}

.action-pill {
  font-size: 10.5px;
  padding: 2px 7px;
  border-radius: 99px;
  background: rgba(16, 185, 129, 0.15);
  color: #6ee7b7;
}

.copilot-footer {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.quick-prompts {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.chip-prompt {
  font-size: 11px;
  padding: 4px 9px;
  border-radius: 999px;
  border: 1px solid rgba(148, 163, 184, 0.18);
  background: rgba(15, 23, 42, 0.7);
  color: #cbd5e1;
  cursor: pointer;
}

.chat-input-box {
  display: flex;
  gap: 6px;
}

.chat-input-box input {
  flex: 1;
}

.send-btn {
  width: 34px;
  border-radius: 8px;
  border: none;
  background: var(--accent);
  color: #fff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.send-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
</style>

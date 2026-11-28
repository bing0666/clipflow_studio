<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import {
  X,
  Plus,
  Trash2,
  Save,
  Mic,
  Users,
  Upload,
  Sparkles,
  Volume2,
  Square,
  ZoomIn
} from 'lucide-vue-next'
import { useStudioStore } from '../stores/studioStore'
import type { StudioAsset } from '../types/studio'

const props = defineProps<{
  visible: boolean
}>()

const emit = defineEmits<{
  (e: 'close'): void
}>()

type ViewSlot = 'front' | 'left' | 'right'

const store = useStudioStore()
const activeTab = ref<'NARRATOR' | 'CHARACTER'>('CHARACTER')
const selectedKey = ref<string>('')
const editForm = ref<StudioAsset | null>(null)
const aliasesText = ref('')
const saving = ref(false)
const busyViewSlot = ref<'all' | ViewSlot | null>(null)
const audioBusy = ref(false)
const tipText = ref('')
const tipError = ref(false)

// 大图预览状态
const lightboxSlot = ref<ViewSlot | null>(null)

// 主表单播放器与侧边栏快速试听实例
const mainAudioRef = ref<HTMLAudioElement | null>(null)
const quickPlayingKey = ref<string | null>(null)
let quickAudio: HTMLAudioElement | null = null

const voiceOptions = [
  { value: 'zh-CN-YunxiNeural', label: '沉稳男声（云希）' },
  { value: 'zh-CN-YunjianNeural', label: '热血青年男声（云健）' },
  { value: 'zh-CN-YunyangNeural', label: '阳光温润男声（云扬）' },
  { value: 'zh-CN-XiaoxiaoNeural', label: '温柔清冷女声（晓晓）' },
  { value: 'zh-CN-XiaoyiNeural', label: '灵动少女女声（晓伊）' }
]

const voiceLabelMap: Record<string, string> = {
  'zh-CN-YunxiNeural': '云希 · 沉稳男声',
  'zh-CN-YunjianNeural': '云健 · 热血男声',
  'zh-CN-YunyangNeural': '云扬 · 温润男声',
  'zh-CN-XiaoxiaoNeural': '晓晓 · 温柔女声',
  'zh-CN-XiaoyiNeural': '晓伊 · 灵动女声'
}

const viewSlots: Array<{ slot: ViewSlot; label: string; hint: string }> = [
  { slot: 'front', label: '正面立绘', hint: '正面全身标准像' },
  { slot: 'left', label: '左侧视图', hint: '左侧 90° 轮廓' },
  { slot: 'right', label: '右侧视图', hint: '右侧 90° 轮廓' }
]

const filteredAssets = computed(() =>
  store.assetLibrary.filter((a) => a.assetType === activeTab.value)
)

const narratorCount = computed(() =>
  store.assetLibrary.filter((a) => a.assetType === 'NARRATOR').length
)

const characterCount = computed(() =>
  store.assetLibrary.filter((a) => a.assetType === 'CHARACTER').length
)

function setFeedback(msg: string, isErr = false) {
  tipText.value = msg
  tipError.value = isErr
}

function getSlotImage(asset: StudioAsset | null, slot: ViewSlot): string {
  if (!asset) return ''
  if (slot === 'front') return asset.frontImageUrl || asset.avatarUrl || ''
  if (slot === 'left') return asset.leftImageUrl || ''
  return asset.rightImageUrl || ''
}

function countViews(asset: StudioAsset): number {
  let n = 0
  if (asset.frontImageUrl || asset.avatarUrl) n++
  if (asset.leftImageUrl) n++
  if (asset.rightImageUrl) n++
  return n
}

function selectAsset(item: StudioAsset) {
  selectedKey.value = item.assetKey
  editForm.value = {
    ...item,
    aliases: [...(item.aliases || [])],
    frontImageUrl: item.frontImageUrl || item.avatarUrl || '',
    leftImageUrl: item.leftImageUrl || '',
    rightImageUrl: item.rightImageUrl || '',
    sampleAudioUrl: item.sampleAudioUrl || '',
    sampleText:
      item.sampleText ||
      (item.assetType === 'NARRATOR'
        ? `大家好，现在为您播放的是${item.name}解说试听，节奏自然清晰。`
        : `我是${item.name}，接下来的每一幕故事，就由我来演绎！`)
  }
  aliasesText.value = (item.aliases || []).join('，')
  setFeedback('')
}

function switchTab(tab: 'NARRATOR' | 'CHARACTER') {
  stopQuickAudio()
  activeTab.value = tab
  const list = store.assetLibrary.filter((a) => a.assetType === tab)
  if (list.length > 0) {
    selectAsset(list[0])
  } else {
    addNewDraft()
  }
}

function addNewDraft() {
  stopQuickAudio()
  const isNarrator = activeTab.value === 'NARRATOR'
  const draft: StudioAsset = {
    assetKey: '',
    assetType: activeTab.value,
    name: isNarrator ? '新旁白预设' : '新角色',
    aliases: [],
    appearance: isNarrator ? '' : '身穿精致服饰，五官立体清晰，眼神灵动',
    styleNote: isNarrator ? '适合日常解说与故事旁白' : '',
    voiceId: isNarrator ? 'zh-CN-YunxiNeural' : 'zh-CN-YunjianNeural',
    speechRate: isNarrator ? 1.15 : 1.12,
    avatarUrl: '',
    frontImageUrl: '',
    leftImageUrl: '',
    rightImageUrl: '',
    sampleAudioUrl: '',
    sampleText: isNarrator
      ? '大家好，这是一段新旁白音色试听，语速清晰自然。'
      : '你好，我是新加入的角色，很高兴在故事里与你见面！'
  }
  selectedKey.value = ''
  editForm.value = draft
  aliasesText.value = ''
  setFeedback('填写信息后可先点击「生成试听」或「保存资产」')
}

async function ensureSavedBeforeAssetAction(): Promise<string | null> {
  if (!editForm.value) return null
  if (editForm.value.assetKey) return editForm.value.assetKey
  await handleSave()
  return editForm.value?.assetKey || null
}

async function handleSave() {
  if (!editForm.value || !editForm.value.name.trim()) return
  saving.value = true
  setFeedback('')
  try {
    const parsedAliases =
      editForm.value.assetType === 'CHARACTER'
        ? aliasesText.value
            .split(/[,，、\s]+/)
            .map((s) => s.trim())
            .filter(Boolean)
        : []
    const payload: StudioAsset = {
      ...editForm.value,
      aliases: parsedAliases
    }
    const prevKeys = new Set(store.assetLibrary.map((a) => a.assetKey))
    await store.saveLibraryAsset(payload)
    const createdOrUpdated =
      (payload.assetKey && store.assetLibrary.find((a) => a.assetKey === payload.assetKey)) ||
      store.assetLibrary.find((a) => !prevKeys.has(a.assetKey)) ||
      filteredAssets.value[filteredAssets.value.length - 1]
    if (createdOrUpdated) {
      selectAsset(createdOrUpdated)
    }
    setFeedback('已保存至全局资产库')
  } catch (err) {
    setFeedback((err as Error).message || '保存失败', true)
  } finally {
    saving.value = false
  }
}

async function handleDelete() {
  if (!editForm.value?.assetKey) {
    const list = filteredAssets.value
    if (list.length > 0) selectAsset(list[0])
    return
  }
  saving.value = true
  setFeedback('')
  try {
    await store.deleteLibraryAsset(editForm.value.assetKey)
    const nextList = filteredAssets.value
    if (nextList.length > 0) {
      selectAsset(nextList[0])
    } else {
      editForm.value = null
    }
    setFeedback('资产已移除')
  } catch (err) {
    setFeedback((err as Error).message || '删除失败', true)
  } finally {
    saving.value = false
  }
}

async function handleViewUpload(slot: ViewSlot, evt: Event) {
  const input = evt.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file || !editForm.value) return
  busyViewSlot.value = slot
  setFeedback('')
  try {
    const key = await ensureSavedBeforeAssetAction()
    if (key) {
      await store.uploadLibraryAvatar(key, file, slot)
      const refreshed = store.assetLibrary.find((a) => a.assetKey === key)
      if (refreshed) selectAsset(refreshed)
      const slotName = slot === 'front' ? '正面立绘' : slot === 'left' ? '左侧视图' : '右侧视图'
      setFeedback(`${slotName}上传成功`)
    }
  } catch (err) {
    setFeedback((err as Error).message || '上传视角图片失败', true)
  } finally {
    busyViewSlot.value = null
    input.value = ''
  }
}

async function handleGenerateViews(view: 'all' | ViewSlot) {
  if (!editForm.value) return
  busyViewSlot.value = view
  setFeedback(view === 'all' ? '正在为您生成正/左/右一致的角色三视图...' : '正在生成角色视角图...')
  try {
    await handleSave()
    const key = editForm.value?.assetKey
    if (!key) return
    await store.generateLibraryCharacterViews(key, view)
    const refreshed = store.assetLibrary.find((a) => a.assetKey === key)
    if (refreshed) selectAsset(refreshed)
    setFeedback(view === 'all' ? '角色正/左/右三视图已生成完成' : '单视角角色图已更新')
  } catch (err) {
    setFeedback((err as Error).message || '生成角色视图失败', true)
  } finally {
    busyViewSlot.value = null
  }
}

async function handlePreviewVoice() {
  if (!editForm.value) return
  stopQuickAudio()
  audioBusy.value = true
  setFeedback('正在合成试听语音...')
  try {
    const res = await store.previewLibraryVoice({
      assetKey: editForm.value.assetKey || undefined,
      assetType: editForm.value.assetType,
      name: editForm.value.name,
      voiceId: editForm.value.voiceId,
      speechRate: editForm.value.speechRate,
      sampleText: editForm.value.sampleText
    })
    editForm.value.sampleAudioUrl = res.audioUrl
    editForm.value.sampleText = res.sampleText
    setFeedback(`配音试听已就绪（${(res.durationMs / 1000).toFixed(1)} 秒）`)
    await nextTick()
    if (mainAudioRef.value) {
      mainAudioRef.value.currentTime = 0
      mainAudioRef.value.play().catch(() => {})
    }
  } catch (err) {
    setFeedback((err as Error).message || '合成试听语音失败', true)
  } finally {
    audioBusy.value = false
  }
}

async function handleAudioUpload(evt: Event) {
  const input = evt.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file || !editForm.value) return
  audioBusy.value = true
  setFeedback('')
  try {
    const key = await ensureSavedBeforeAssetAction()
    if (key) {
      await store.uploadLibraryAudio(key, file)
      const refreshed = store.assetLibrary.find((a) => a.assetKey === key)
      if (refreshed) selectAsset(refreshed)
      setFeedback('参考配音音频已上传，可直接点击播放')
      await nextTick()
      mainAudioRef.value?.play().catch(() => {})
    }
  } catch (err) {
    setFeedback((err as Error).message || '上传音频失败', true)
  } finally {
    audioBusy.value = false
    input.value = ''
  }
}

function stopQuickAudio() {
  if (quickAudio) {
    quickAudio.pause()
    quickAudio = null
  }
  quickPlayingKey.value = null
}

async function toggleQuickPlay(item: StudioAsset) {
  if (quickPlayingKey.value === item.assetKey) {
    stopQuickAudio()
    return
  }
  stopQuickAudio()
  mainAudioRef.value?.pause()

  let url = item.sampleAudioUrl
  if (!url) {
    try {
      quickPlayingKey.value = item.assetKey
      const res = await store.previewLibraryVoice({
        assetKey: item.assetKey,
        assetType: item.assetType,
        name: item.name,
        voiceId: item.voiceId,
        speechRate: item.speechRate,
        sampleText: item.sampleText
      })
      url = res.audioUrl
      if (editForm.value?.assetKey === item.assetKey) {
        editForm.value.sampleAudioUrl = url
      }
    } catch (err) {
      quickPlayingKey.value = null
      setFeedback((err as Error).message || '试听失败', true)
      return
    }
  }
  if (!url) return

  quickPlayingKey.value = item.assetKey
  quickAudio = new Audio(url)
  quickAudio.onended = () => {
    if (quickPlayingKey.value === item.assetKey) {
      quickPlayingKey.value = null
    }
  }
  quickAudio.onerror = () => {
    quickPlayingKey.value = null
  }
  quickAudio.play().catch(() => {
    quickPlayingKey.value = null
  })
}

watch(
  () => props.visible,
  async (val) => {
    if (val) {
      await store.loadAssets()
      const list = filteredAssets.value
      if (list.length > 0) {
        const cur = list.find((a) => a.assetKey === selectedKey.value) || list[0]
        selectAsset(cur)
      } else {
        addNewDraft()
      }
    } else {
      stopQuickAudio()
      lightboxSlot.value = null
    }
  }
)

onBeforeUnmount(() => {
  stopQuickAudio()
})
</script>

<template>
  <div v-if="visible" class="asset-mask" @click.self="emit('close')">
    <div class="asset-dialog">
      <div class="asset-header">
        <div>
          <h3>角色与旁白资产管理中心</h3>
          <p>统一维护角色的「正面 · 左侧 · 右侧」三视图形象与专属配音试听，在任意工作流节点与分镜中随时切换复用</p>
        </div>
        <button class="close-btn" @click="emit('close')"><X :size="16" /></button>
      </div>

      <div class="asset-body">
        <!-- 左侧：角色库 / 旁白库列表（自带一键试听小喇叭） -->
        <aside class="asset-sidebar">
          <div class="cat-tabs">
            <button
              type="button"
              class="cat-tab"
              :class="{ active: activeTab === 'CHARACTER' }"
              @click="switchTab('CHARACTER')"
            >
              <Users :size="13" />
              <span>角色库 ({{ characterCount }})</span>
            </button>
            <button
              type="button"
              class="cat-tab"
              :class="{ active: activeTab === 'NARRATOR' }"
              @click="switchTab('NARRATOR')"
            >
              <Mic :size="13" />
              <span>旁白库 ({{ narratorCount }})</span>
            </button>
          </div>

          <div class="sidebar-action">
            <button type="button" class="add-asset-btn" @click="addNewDraft">
              <Plus :size="13" />
              <span>{{ activeTab === 'CHARACTER' ? '新增角色资产' : '新增旁白资产' }}</span>
            </button>
          </div>

          <div class="asset-list">
            <div
              v-for="item in filteredAssets"
              :key="item.assetKey"
              class="asset-item"
              :class="{ selected: item.assetKey === selectedKey }"
              @click="selectAsset(item)"
            >
              <img
                v-if="item.frontImageUrl || item.avatarUrl"
                :src="item.frontImageUrl || item.avatarUrl"
                class="item-avatar-img"
                alt=""
              />
              <span v-else class="item-avatar" :class="{ narrator: item.assetType === 'NARRATOR' }">
                {{ item.name.slice(0, 1) }}
              </span>

              <div class="item-meta">
                <div class="item-name-row">
                  <span class="item-name">{{ item.name }}</span>
                  <span
                    v-if="item.assetType === 'CHARACTER' && countViews(item) > 0"
                    class="views-badge"
                  >
                    {{ countViews(item) }}视图
                  </span>
                </div>
                <span class="item-sub">{{ voiceLabelMap[item.voiceId] || '中文配音' }} · {{ item.speechRate }}倍速</span>
              </div>

              <button
                type="button"
                class="quick-audio-btn"
                :class="{ playing: quickPlayingKey === item.assetKey }"
                :title="quickPlayingKey === item.assetKey ? '停止试听' : '试听配音'"
                @click.stop="toggleQuickPlay(item)"
              >
                <Square v-if="quickPlayingKey === item.assetKey" :size="11" />
                <Volume2 v-else :size="13" />
              </button>
            </div>
          </div>
        </aside>

        <!-- 右侧：资产详情编辑（角色含三视图设定区 + 配音试听播放器；旁白含纯净配音试听播放器） -->
        <section v-if="editForm" class="asset-main">
          <!-- 角色专属：正面 / 左侧 / 右侧 三视图设定画廊 -->
          <template v-if="editForm.assetType === 'CHARACTER'">
            <div class="turnaround-panel">
              <div class="turnaround-head">
                <div>
                  <h4>角色多视角设定图（正面 · 左侧 · 右侧）</h4>
                  <p>支持一键生成同服装五官三视图，或单独上传各个角度的参考立绘，点击图片可放大查看</p>
                </div>
                <button
                  type="button"
                  class="btn btn-sm btn-primary"
                  :disabled="busyViewSlot !== null || saving"
                  @click="handleGenerateViews('all')"
                >
                  <Sparkles :size="12" />
                  <span>{{ busyViewSlot === 'all' ? '正在生成三视图...' : 'AI 一键生成三视图' }}</span>
                </button>
              </div>

              <div class="turnaround-grid">
                <div v-for="v in viewSlots" :key="v.slot" class="view-card">
                  <div
                    class="view-stage"
                    :class="{ clickable: !!getSlotImage(editForm, v.slot) }"
                    @click="getSlotImage(editForm, v.slot) && (lightboxSlot = v.slot)"
                  >
                    <span class="angle-pill">{{ v.label }}</span>
                    <button
                      v-if="getSlotImage(editForm, v.slot)"
                      type="button"
                      class="zoom-hint-btn"
                      title="点击放大查看"
                    >
                      <ZoomIn :size="12" />
                    </button>

                    <img
                      v-if="getSlotImage(editForm, v.slot)"
                      :src="getSlotImage(editForm, v.slot)"
                      :alt="v.label"
                      class="view-img"
                    />
                    <div v-else class="view-placeholder">
                      <span class="ph-title">{{ v.label }}</span>
                      <span class="ph-sub">{{ v.hint }}</span>
                    </div>
                  </div>

                  <div class="view-actions">
                    <button
                      type="button"
                      class="mini-view-btn"
                      :disabled="busyViewSlot !== null || saving"
                      @click="handleGenerateViews(v.slot)"
                    >
                      <Sparkles :size="11" />
                      <span>{{ busyViewSlot === v.slot ? '生成中' : 'AI生成' }}</span>
                    </button>
                    <label class="mini-view-btn upload-label">
                      <Upload :size="11" />
                      <span>上传</span>
                      <input
                        type="file"
                        accept="image/png,image/jpeg,image/webp"
                        style="display: none"
                        :disabled="busyViewSlot !== null || saving"
                        @change="handleViewUpload(v.slot, $event)"
                      />
                    </label>
                  </div>
                </div>
              </div>
            </div>

            <div class="grid-2">
              <label class="field">
                <span>角色名称</span>
                <input v-model="editForm.name" placeholder="例如：林风 / 苏清 / 小美" />
              </label>
              <label class="field">
                <span>文内常见称呼（逗号分隔，自动匹配角色台词）</span>
                <input v-model="aliasesText" placeholder="例如：少年，黑衣少年" />
              </label>
            </div>

            <div class="grid-2">
              <label class="field">
                <span>角色固定外貌与衣着描述</span>
                <textarea
                  v-model="editForm.appearance"
                  rows="2"
                  placeholder="例如：黑衣少年剑客，黑色碎发，身穿深色劲装，腰佩长剑，眼神坚毅凌厉"
                />
              </label>
              <label class="field">
                <span>人物定位备注（选填）</span>
                <textarea
                  v-model="editForm.styleNote"
                  rows="2"
                  placeholder="例如：热血男主 / 清冷师妹 / 反派长老"
                />
              </label>
            </div>
          </template>

          <!-- 旁白专属头部与基本资料 -->
          <template v-else>
            <div class="narrator-banner">
              <div class="big-avatar narrator">{{ editForm.name?.slice(0, 1) || '旁' }}</div>
              <div class="avatar-info">
                <h4>{{ editForm.name || '未命名旁白' }}</h4>
                <p>旁白仅负责画外音解说配音，不会往分镜画面中注入人物外貌</p>
              </div>
            </div>

            <div class="grid-2">
              <label class="field">
                <span>旁白资产名称</span>
                <input v-model="editForm.name" placeholder="例如：温柔美食女声 / 沉稳故事旁白" />
              </label>
              <label class="field">
                <span>适用风格备注（选填）</span>
                <input v-model="editForm.styleNote" placeholder="例如：适合美食教程、生活治愈旁白" />
              </label>
            </div>
          </template>

          <!-- 角色与旁白共用：配音音色选择 + 在线音频试听播放器 + 本地音频上传 -->
          <div class="voice-studio-card">
            <div class="voice-card-head">
              <div class="voice-title-wrap">
                <Volume2 :size="14" class="voice-icon" />
                <span>{{ editForm.assetType === 'CHARACTER' ? '角色专属配音与试听' : '旁白解说音色与试听' }}</span>
              </div>
              <div class="voice-head-btns">
                <button
                  type="button"
                  class="btn btn-sm btn-primary"
                  :disabled="audioBusy"
                  @click="handlePreviewVoice"
                >
                  <Volume2 :size="12" />
                  <span>{{ audioBusy ? '合成中...' : '生成并试听配音' }}</span>
                </button>
                <label class="btn btn-sm" style="cursor: pointer">
                  <Upload :size="12" />
                  <span>上传音频</span>
                  <input
                    type="file"
                    accept="audio/mpeg,audio/wav,audio/mp4,audio/x-m4a,audio/ogg,.mp3,.wav,.m4a,.ogg"
                    style="display: none"
                    :disabled="audioBusy"
                    @change="handleAudioUpload"
                  />
                </label>
              </div>
            </div>

            <div class="grid-voice">
              <label class="field">
                <span>绑定中文音色</span>
                <select v-model="editForm.voiceId">
                  <option v-for="v in voiceOptions" :key="v.value" :value="v.value">{{ v.label }}</option>
                </select>
              </label>
              <label class="field">
                <span>语速倍率</span>
                <input v-model.number="editForm.speechRate" type="number" step="0.05" min="0.7" max="1.6" />
              </label>
              <label class="field">
                <span>试听台词文本（可自由修改试听）</span>
                <input v-model="editForm.sampleText" placeholder="输入一句台词点击右上角生成并试听..." />
              </label>
            </div>

            <div v-if="editForm.sampleAudioUrl" class="audio-player-row">
              <audio
                ref="mainAudioRef"
                :src="editForm.sampleAudioUrl"
                controls
                preload="metadata"
                class="asset-audio-player"
              />
            </div>
            <div v-else class="audio-empty-hint">
              当前尚未生成试听文件，点击右上角「生成并试听配音」即可立即收听效果。
            </div>
          </div>

          <div class="asset-footer">
            <div class="footer-left">
              <button
                v-if="editForm.assetKey && !(editForm.assetType === 'NARRATOR' && narratorCount <= 1)"
                type="button"
                class="btn btn-danger-ghost"
                :disabled="saving"
                @click="handleDelete"
              >
                <Trash2 :size="13" /> 删除此资产
              </button>
              <span v-if="tipText" class="save-tip" :class="{ err: tipError }">{{ tipText }}</span>
            </div>

            <button type="button" class="btn btn-primary" :disabled="saving" @click="handleSave">
              <Save :size="13" /> 保存资产
            </button>
          </div>
        </section>
      </div>

      <!-- 角色立绘大图查看弹窗（支持正/左/右切换查看） -->
      <div v-if="lightboxSlot && editForm" class="lightbox-mask" @click.self="lightboxSlot = null">
        <div class="lightbox-card">
          <div class="lightbox-top">
            <div class="lightbox-tabs">
              <button
                v-for="v in viewSlots"
                :key="v.slot"
                type="button"
                class="lb-tab"
                :class="{ active: lightboxSlot === v.slot }"
                :disabled="!getSlotImage(editForm, v.slot)"
                @click="lightboxSlot = v.slot"
              >
                {{ editForm.name }} · {{ v.label }}
              </button>
            </div>
            <button type="button" class="close-btn" @click="lightboxSlot = null"><X :size="15" /></button>
          </div>
          <div class="lightbox-body">
            <img :src="getSlotImage(editForm, lightboxSlot)" alt="" class="lightbox-img" />
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.asset-mask {
  position: absolute;
  inset: 0;
  z-index: 270;
  background: rgba(3, 6, 15, 0.82);
  backdrop-filter: blur(8px);
  display: flex;
  align-items: center;
  justify-content: center;
}

.asset-dialog {
  position: relative;
  width: min(960px, 95%);
  height: min(740px, 91%);
  background: #0b1120;
  border: 1px solid rgba(148, 163, 184, 0.24);
  border-radius: 16px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  box-shadow: 0 30px 80px rgba(0, 0, 0, 0.78);
}

.asset-header {
  padding: 14px 20px;
  border-bottom: 1px solid var(--border-subtle);
  display: flex;
  justify-content: space-between;
  align-items: center;
  background: rgba(15, 23, 42, 0.75);
}

.asset-header h3 {
  margin: 0;
  font-size: 15px;
  color: #f8fafc;
}

.asset-header p {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--text-secondary);
}

.close-btn {
  border: none;
  background: rgba(148, 163, 184, 0.12);
  color: #cbd5e1;
  width: 30px;
  height: 30px;
  border-radius: 8px;
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
}

.asset-body {
  flex: 1;
  display: grid;
  grid-template-columns: 272px 1fr;
  min-height: 0;
}

.asset-sidebar {
  border-right: 1px solid var(--border-subtle);
  background: rgba(8, 13, 25, 0.75);
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.cat-tabs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
  padding: 12px 12px 8px;
}

.cat-tab {
  height: 34px;
  border-radius: 8px;
  border: 1px solid rgba(148, 163, 184, 0.14);
  background: rgba(15, 23, 42, 0.6);
  color: #94a3b8;
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  cursor: pointer;
}

.cat-tab.active {
  background: rgba(99, 102, 241, 0.22);
  border-color: rgba(129, 140, 248, 0.55);
  color: #fff;
}

.sidebar-action {
  padding: 0 12px 10px;
}

.add-asset-btn {
  width: 100%;
  height: 32px;
  border-radius: 8px;
  border: 1px dashed rgba(129, 140, 248, 0.45);
  background: rgba(99, 102, 241, 0.1);
  color: #c7d2fe;
  font-size: 12px;
  font-weight: 600;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  cursor: pointer;
}

.add-asset-btn:hover {
  background: rgba(99, 102, 241, 0.2);
  color: #fff;
}

.asset-list {
  flex: 1;
  overflow-y: auto;
  padding: 0 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.asset-item {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 8px 9px;
  border-radius: 10px;
  border: 1px solid transparent;
  background: rgba(15, 23, 42, 0.45);
  cursor: pointer;
  transition: all 0.15s ease;
}

.asset-item:hover {
  background: rgba(30, 41, 72, 0.55);
}

.asset-item.selected {
  background: rgba(99, 102, 241, 0.18);
  border-color: rgba(129, 140, 248, 0.48);
}

.item-avatar,
.item-avatar-img {
  width: 36px;
  height: 36px;
  border-radius: 8px;
  flex-shrink: 0;
  object-fit: cover;
  object-position: top center;
}

.item-avatar {
  background: linear-gradient(135deg, rgba(245, 158, 11, 0.3), rgba(236, 72, 153, 0.3));
  border: 1px solid rgba(245, 158, 11, 0.4);
  color: #fde68a;
  font-size: 13px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
}

.item-avatar.narrator {
  background: linear-gradient(135deg, rgba(56, 189, 248, 0.25), rgba(99, 102, 241, 0.25));
  border-color: rgba(56, 189, 248, 0.4);
  color: #bae6fd;
}

.item-meta {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  flex: 1;
}

.item-name-row {
  display: flex;
  align-items: center;
  gap: 5px;
}

.item-name {
  font-size: 13px;
  font-weight: 600;
  color: #f1f5f9;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.views-badge {
  font-size: 9.5px;
  padding: 1px 5px;
  border-radius: 4px;
  background: rgba(16, 185, 129, 0.18);
  color: #6ee7b7;
  flex-shrink: 0;
}

.item-sub {
  font-size: 11px;
  color: #94a3b8;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.quick-audio-btn {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  border: 1px solid rgba(148, 163, 184, 0.2);
  background: rgba(15, 23, 42, 0.75);
  color: #cbd5e1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  cursor: pointer;
}

.quick-audio-btn:hover {
  border-color: #818cf8;
  color: #fff;
}

.quick-audio-btn.playing {
  background: rgba(99, 102, 241, 0.32);
  border-color: #818cf8;
  color: #a5b4fc;
}

.asset-main {
  padding: 16px 20px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 13px;
}

/* 角色三视图设定画廊 */
.turnaround-panel {
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(15, 23, 42, 0.65);
  border: 1px solid rgba(148, 163, 184, 0.18);
  display: flex;
  flex-direction: column;
  gap: 11px;
}

.turnaround-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.turnaround-head h4 {
  margin: 0;
  font-size: 13.5px;
  font-weight: 700;
  color: #f8fafc;
}

.turnaround-head p {
  margin: 3px 0 0;
  font-size: 11.5px;
  color: #94a3b8;
}

.turnaround-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 10px;
}

.view-card {
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.18);
  background: #101729;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.view-stage {
  position: relative;
  height: 196px;
  background: #141c2f;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
}

.view-stage.clickable {
  cursor: zoom-in;
}

.angle-pill {
  position: absolute;
  top: 7px;
  left: 7px;
  z-index: 3;
  font-size: 10.5px;
  font-weight: 600;
  padding: 2px 7px;
  border-radius: 5px;
  background: rgba(8, 13, 25, 0.78);
  border: 1px solid rgba(148, 163, 184, 0.24);
  color: #e2e8f0;
}

.zoom-hint-btn {
  position: absolute;
  top: 7px;
  right: 7px;
  z-index: 3;
  width: 24px;
  height: 24px;
  border-radius: 6px;
  border: 1px solid rgba(148, 163, 184, 0.24);
  background: rgba(8, 13, 25, 0.75);
  color: #cbd5e1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: zoom-in;
}

.view-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  transition: transform 0.2s ease;
}

.view-stage.clickable:hover .view-img {
  transform: scale(1.03);
}

.view-placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  color: #64748b;
}

.ph-title {
  font-size: 12.5px;
  font-weight: 600;
  color: #94a3b8;
}

.ph-sub {
  font-size: 11px;
}

.view-actions {
  display: grid;
  grid-template-columns: 1fr 1fr;
  border-top: 1px solid rgba(148, 163, 184, 0.13);
  background: rgba(9, 14, 26, 0.85);
}

.mini-view-btn {
  height: 28px;
  border: none;
  border-right: 1px solid rgba(148, 163, 184, 0.12);
  background: transparent;
  color: #cbd5e1;
  font-size: 11px;
  font-weight: 500;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  cursor: pointer;
}

.mini-view-btn:last-child {
  border-right: none;
}

.mini-view-btn:hover:not(:disabled) {
  background: rgba(99, 102, 241, 0.18);
  color: #fff;
}

.mini-view-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.upload-label {
  cursor: pointer;
}

/* 旁白资产头部 */
.narrator-banner {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(15, 23, 42, 0.65);
  border: 1px solid var(--border-subtle);
}

.big-avatar {
  width: 48px;
  height: 48px;
  border-radius: 12px;
  flex-shrink: 0;
  background: linear-gradient(135deg, rgba(56, 189, 248, 0.25), rgba(99, 102, 241, 0.25));
  border: 1px solid rgba(56, 189, 248, 0.45);
  color: #bae6fd;
  font-size: 18px;
  font-weight: 800;
  display: flex;
  align-items: center;
  justify-content: center;
}

.avatar-info {
  flex: 1;
  min-width: 0;
}

.avatar-info h4 {
  margin: 0;
  font-size: 14.5px;
  color: #f8fafc;
}

.avatar-info p {
  margin: 4px 0 0;
  font-size: 11.5px;
  color: #94a3b8;
}

.grid-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 11px;
}

/* 配音与在线音频试听卡片 */
.voice-studio-card {
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(15, 23, 42, 0.65);
  border: 1px solid rgba(99, 102, 241, 0.26);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.voice-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.voice-title-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 700;
  color: #e0e7ff;
}

.voice-icon {
  color: #818cf8;
}

.voice-head-btns {
  display: flex;
  align-items: center;
  gap: 7px;
}

.grid-voice {
  display: grid;
  grid-template-columns: 185px 96px 1fr;
  gap: 10px;
}

.audio-player-row {
  padding-top: 2px;
}

.asset-audio-player {
  width: 100%;
  height: 36px;
  border-radius: 8px;
}

.audio-empty-hint {
  font-size: 11.5px;
  color: #94a3b8;
  padding: 6px 10px;
  border-radius: 7px;
  background: rgba(8, 13, 25, 0.55);
}

.field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.field span {
  font-size: 11.5px;
  font-weight: 500;
  color: var(--text-secondary);
}

.asset-footer {
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--border-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.footer-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.save-tip {
  font-size: 12px;
  color: #34d399;
}

.save-tip.err {
  color: #fda4af;
}

/* 立绘大图预览弹层 */
.lightbox-mask {
  position: absolute;
  inset: 0;
  z-index: 320;
  background: rgba(4, 7, 15, 0.88);
  backdrop-filter: blur(8px);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
}

.lightbox-card {
  width: min(560px, 92%);
  height: min(650px, 92%);
  background: #0f172a;
  border: 1px solid rgba(148, 163, 184, 0.28);
  border-radius: 14px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  box-shadow: 0 28px 70px rgba(0, 0, 0, 0.85);
}

.lightbox-top {
  padding: 10px 14px;
  border-bottom: 1px solid var(--border-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.lightbox-tabs {
  display: flex;
  gap: 6px;
}

.lb-tab {
  height: 28px;
  padding: 0 11px;
  border-radius: 7px;
  border: 1px solid rgba(148, 163, 184, 0.2);
  background: rgba(15, 23, 42, 0.7);
  color: #cbd5e1;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.lb-tab.active {
  background: rgba(99, 102, 241, 0.26);
  border-color: #818cf8;
  color: #fff;
}

.lb-tab:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.lightbox-body {
  flex: 1;
  min-height: 0;
  background: #141c2f;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 12px;
}

.lightbox-img {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
}
</style>

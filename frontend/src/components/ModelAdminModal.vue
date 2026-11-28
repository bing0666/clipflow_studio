<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { X, CheckCircle2, Plus, Trash2, Save, Zap, Cpu, Image, Video, Volume2 } from 'lucide-vue-next'
import { studioApi } from '../api/studioApi'
import type { AiModeProfile, AiModeStoreState } from '../types/studio'

// 出片方式与多模型通道后台管理弹窗：每种方式独立维护一套 LLM / 生图 / 图生视频 / TTS 模型配置
const props = defineProps<{
  visible: boolean
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'updated', state: AiModeStoreState): void
}>()

const loading = ref(false)
const saving = ref(false)
const activeModeId = ref('')
const profiles = ref<AiModeProfile[]>([])
const selectedId = ref('')
const editForm = ref<AiModeProfile | null>(null)
const tipText = ref('')

const isCurrentActive = computed(() => editForm.value?.modeId === activeModeId.value)

async function loadState() {
  loading.value = true
  try {
    const state = await studioApi.getModes()
    applyState(state)
  } finally {
    loading.value = false
  }
}

function applyState(state: AiModeStoreState) {
  activeModeId.value = state.activeModeId
  profiles.value = state.profiles
  const targetId = state.profiles.some((p) => p.modeId === selectedId.value)
    ? selectedId.value
    : state.activeModeId
  selectProfile(targetId)
  emit('updated', state)
}

function selectProfile(modeId: string) {
  selectedId.value = modeId
  const found = profiles.value.find((p) => p.modeId === modeId)
  if (found) {
    editForm.value = { ...found }
  }
}

function addCustomMode() {
  const newId = 'custom_mode_' + Math.floor(Date.now() / 1000)
  const draft: AiModeProfile = {
    modeId: newId,
    modeName: '自定义出片方式',
    description: '独立配置专属的编剧大模型、首帧生图、图生视频与配音模型组合',
    llmProvider: 'openai',
    llmBaseUrl: 'https://llm-2dpd0bisn9bhbizl.cn-beijing.maas.aliyuncs.com/compatible-mode/v1',
    llmApiKey: '',
    llmModel: 'qwen3.5-plus',
    imageProvider: 'bailian',
    imageBaseUrl: 'https://dashscope.aliyuncs.com',
    imageApiKey: '',
    imageModel: 'z-image-turbo',
    videoMode: 'cloud_i2v',
    videoProvider: 'bailian',
    videoBaseUrl: 'https://dashscope.aliyuncs.com',
    videoApiKey: '',
    videoModel: 'wan2.6-i2v-flash',
    videoResolution: '720P',
    videoDurationSec: 5,
    ttsProvider: 'edge',
    ttsBaseUrl: '',
    ttsApiKey: '',
    defaultVoice: 'zh-CN-YunxiNeural'
  }
  profiles.value = [...profiles.value, draft]
  selectProfile(newId)
}

async function handleSave(andActivate: boolean) {
  if (!editForm.value) return
  saving.value = true
  tipText.value = ''
  try {
    const state = await studioApi.saveModeProfile(editForm.value, andActivate)
    applyState(state)
    tipText.value = andActivate ? '已保存并切换为当前生效方式' : '方式配置已保存'
  } catch (err) {
    tipText.value = err instanceof Error ? err.message : '保存失败'
  } finally {
    saving.value = false
  }
}

async function handleQuickActivate(modeId: string) {
  saving.value = true
  tipText.value = ''
  try {
    const state = await studioApi.activateMode(modeId)
    applyState(state)
    tipText.value = '已切换生效方式，点击「运行全图」即可按新方式生成动态画面'
  } catch (err) {
    tipText.value = err instanceof Error ? err.message : '切换失败'
  } finally {
    saving.value = false
  }
}

async function handleDelete(modeId: string) {
  if (profiles.value.length <= 1) return
  saving.value = true
  try {
    const state = await studioApi.deleteModeProfile(modeId)
    applyState(state)
  } finally {
    saving.value = false
  }
}

watch(
  () => props.visible,
  (val) => {
    if (val) {
      tipText.value = ''
      loadState()
    }
  }
)

onMounted(() => {
  loadState()
})
</script>

<template>
  <div v-if="visible" class="admin-mask" @click.self="emit('close')">
    <div class="admin-dialog">
      <!-- 顶栏 -->
      <div class="admin-header">
        <div>
          <h3>出片方式与多模型通道管理后台</h3>
          <p>每种出片方式独立绑定专属的编剧 LLM、分镜生图、图生视频（I2V）与语音合成模型，一键切换互不干扰</p>
        </div>
        <button class="close-btn" @click="emit('close')"><X :size="16" /></button>
      </div>

      <div class="admin-body">
        <!-- 左侧：出片方式列表 -->
        <aside class="mode-sidebar">
          <div class="sidebar-top">
            <span>出片方式档案 ({{ profiles.length }})</span>
            <button class="add-mode-btn" @click="addCustomMode">
              <Plus :size="12" /> 新增方式
            </button>
          </div>

          <div class="mode-list">
            <div
              v-for="item in profiles"
              :key="item.modeId"
              class="mode-card"
              :class="{ selected: item.modeId === selectedId }"
              @click="selectProfile(item.modeId)"
            >
              <div class="mode-card-row">
                <span class="mode-title">{{ item.modeName }}</span>
                <span v-if="item.modeId === activeModeId" class="active-badge">
                  <CheckCircle2 :size="11" /> 生效中
                </span>
              </div>
              <div class="mode-tags">
                <span class="mini-tag">{{ item.videoMode === 'cloud_i2v' ? '真动态 I2V' : '本机口型漫' }}</span>
                <span class="mini-tag">{{ item.videoModel || item.imageProvider }}</span>
              </div>
              <div v-if="item.modeId !== activeModeId" class="quick-row">
                <button
                  type="button"
                  class="quick-use-btn"
                  :disabled="saving"
                  @click.stop="handleQuickActivate(item.modeId)"
                >
                  设为当前生效
                </button>
              </div>
            </div>
          </div>
        </aside>

        <!-- 右侧：四维模型参数表单 -->
        <section v-if="editForm" class="config-main">
          <div class="section-box base-meta">
            <div class="grid-2">
              <label class="field">
                <span>方式名称</span>
                <input v-model="editForm.modeName" placeholder="例如：阿里百炼全动态图生视频" />
              </label>
              <label class="field">
                <span>方式标识 ID</span>
                <input v-model="editForm.modeId" disabled />
              </label>
            </div>
            <label class="field">
              <span>方式说明</span>
              <input v-model="editForm.description" />
            </label>
          </div>

          <!-- 1. 编剧与导演 LLM -->
          <div class="section-box">
            <div class="sec-title"><Cpu :size="14" /> 1. 剧本改编与分镜导演大模型（LLM）</div>
            <div class="grid-3">
              <label class="field">
                <span>通道类型</span>
                <select v-model="editForm.llmProvider">
                  <option value="antigravity">本机 Antigravity (免 Key)</option>
                  <option value="openai">OpenAI / 百炼 / DeepSeek 兼容</option>
                  <option value="mock">本地离线 Mock</option>
                </select>
              </label>
              <label class="field">
                <span>模型名称</span>
                <input v-model="editForm.llmModel" placeholder="qwen3.5-plus / deepseek-chat / flash" />
              </label>
              <label class="field">
                <span>API Key（本机免填）</span>
                <input v-model="editForm.llmApiKey" placeholder="sk-..." />
              </label>
            </div>
            <label v-if="editForm.llmProvider === 'openai'" class="field">
              <span>LLM 接口地址（Base URL）</span>
              <input v-model="editForm.llmBaseUrl" placeholder="https://.../compatible-mode/v1" />
            </label>
          </div>

          <!-- 2. 首帧生图模型 -->
          <div class="section-box">
            <div class="sec-title"><Image :size="14" /> 2. 9:16 分镜首帧生图模型</div>
            <div class="grid-3">
              <label class="field">
                <span>生图引擎</span>
                <select v-model="editForm.imageProvider">
                  <option value="bailian">阿里云百炼生图 (高速)</option>
                  <option value="antigravity">本机 Antigravity 生图 (免 Key)</option>
                  <option value="openai">SiliconFlow / OpenAI 兼容</option>
                  <option value="mock">本地占位测试图</option>
                </select>
              </label>
              <label class="field">
                <span>生图模型 ID</span>
                <input v-model="editForm.imageModel" placeholder="z-image-turbo / wan2.7-image" />
              </label>
              <label class="field">
                <span>生图 API Key</span>
                <input v-model="editForm.imageApiKey" placeholder="sk-..." />
              </label>
            </div>
            <label v-if="editForm.imageProvider === 'bailian' || editForm.imageProvider === 'openai'" class="field">
              <span>生图网关地址</span>
              <input v-model="editForm.imageBaseUrl" placeholder="https://dashscope.aliyuncs.com" />
            </label>
          </div>

          <!-- 3. 动态视频生成 / 对口型方式 -->
          <div class="section-box highlight-box">
            <div class="sec-title"><Video :size="14" /> 3. 画面动态驱动方式（决定手势、眼神、身体是否全动态）</div>
            <div class="grid-3">
              <label class="field">
                <span>驱动模式</span>
                <select v-model="editForm.videoMode">
                  <option value="cloud_i2v">AI 图生视频全动态 (手/眼神/头发全动)</option>
                  <option value="local_lipsync">本机双帧语音对口型 (仅嘴动+推拉运镜)</option>
                </select>
              </label>
              <template v-if="editForm.videoMode === 'cloud_i2v'">
                <label class="field">
                  <span>视频平台通道</span>
                  <select v-model="editForm.videoProvider">
                    <option value="bailian">阿里云百炼 (通义万相 I2V)</option>
                    <option value="zhipu">智谱 BigModel (CogVideoX)</option>
                  </select>
                </label>
                <label class="field">
                  <span>图生视频模型</span>
                  <input v-model="editForm.videoModel" placeholder="wan2.6-i2v-flash / cogvideox-flash" />
                </label>
              </template>
            </div>

            <div v-if="editForm.videoMode === 'cloud_i2v'" class="grid-3">
              <label class="field">
                <span>分辨率档位</span>
                <select v-model="editForm.videoResolution">
                  <option value="480P">480P (极省流 ¥0.10/s)</option>
                  <option value="720P">720P (推荐 ¥0.15/s)</option>
                  <option value="1080P">1080P (超清 ¥0.25/s)</option>
                </select>
              </label>
              <label class="field">
                <span>单镜生成秒数</span>
                <input v-model.number="editForm.videoDurationSec" type="number" min="3" max="10" />
              </label>
              <label class="field">
                <span>视频 API Key</span>
                <input v-model="editForm.videoApiKey" placeholder="sk-..." />
              </label>
            </div>
            <label v-if="editForm.videoMode === 'cloud_i2v'" class="field">
              <span>视频接口网关（百炼填 https://dashscope.aliyuncs.com）</span>
              <input v-model="editForm.videoBaseUrl" placeholder="https://dashscope.aliyuncs.com" />
            </label>
          </div>

          <!-- 4. TTS 配音 -->
          <div class="section-box">
            <div class="sec-title"><Volume2 :size="14" /> 4. 多角色语音合成</div>
            <div class="grid-2">
              <label class="field">
                <span>语音引擎</span>
                <select v-model="editForm.ttsProvider">
                  <option value="edge">微软免费真人多角色中文配音</option>
                  <option value="openai">兼容在线语音接口</option>
                  <option value="mock">本地测试音</option>
                </select>
              </label>
              <label class="field">
                <span>默认旁白音色</span>
                <select v-model="editForm.defaultVoice">
                  <option value="zh-CN-YunxiNeural">沉稳旁白男声（云希）</option>
                  <option value="zh-CN-YunjianNeural">热血青年男声（云健）</option>
                  <option value="zh-CN-YunyangNeural">阳光温润男声（云扬）</option>
                  <option value="zh-CN-XiaoxiaoNeural">清冷女主女声（晓晓）</option>
                  <option value="zh-CN-XiaoyiNeural">灵动少女女声（晓伊）</option>
                </select>
              </label>
            </div>
          </div>

          <!-- 底部操作栏 -->
          <div class="admin-footer">
            <div class="footer-left">
              <button
                v-if="profiles.length > 1 && !isCurrentActive"
                type="button"
                class="btn btn-danger-ghost"
                :disabled="saving"
                @click="handleDelete(editForm.modeId)"
              >
                <Trash2 :size="13" /> 删除该方式
              </button>
              <span v-if="tipText" class="save-tip">{{ tipText }}</span>
            </div>

            <div class="footer-actions">
              <button type="button" class="btn" :disabled="saving" @click="handleSave(false)">
                <Save :size="13" /> 仅保存参数
              </button>
              <button type="button" class="btn btn-primary" :disabled="saving" @click="handleSave(true)">
                <Zap :size="13" /> {{ isCurrentActive ? '保存当前生效配置' : '保存并立即启用该方式' }}
              </button>
            </div>
          </div>
        </section>
      </div>
    </div>
  </div>
</template>

<style scoped>
.admin-mask {
  position: absolute;
  inset: 0;
  z-index: 260;
  background: rgba(3, 6, 15, 0.8);
  backdrop-filter: blur(8px);
  display: flex;
  align-items: center;
  justify-content: center;
}

.admin-dialog {
  width: min(980px, 95%);
  height: min(760px, 90%);
  background: #0b1120;
  border: 1px solid rgba(148, 163, 184, 0.24);
  border-radius: 16px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  box-shadow: 0 30px 80px rgba(0, 0, 0, 0.78);
}

.admin-header {
  padding: 15px 20px;
  border-bottom: 1px solid var(--border-subtle);
  display: flex;
  justify-content: space-between;
  align-items: center;
  background: rgba(15, 23, 42, 0.7);
}

.admin-header h3 {
  margin: 0;
  font-size: 15px;
  color: #f8fafc;
}

.admin-header p {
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

.admin-body {
  flex: 1;
  display: grid;
  grid-template-columns: 270px 1fr;
  min-height: 0;
}

.mode-sidebar {
  border-right: 1px solid var(--border-subtle);
  background: rgba(8, 13, 25, 0.85);
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.sidebar-top {
  padding: 12px 14px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--text-secondary);
  border-bottom: 1px solid rgba(148, 163, 184, 0.08);
}

.add-mode-btn {
  border: 1px solid rgba(99, 102, 241, 0.4);
  background: rgba(99, 102, 241, 0.14);
  color: #a5b4fc;
  border-radius: 6px;
  padding: 3px 8px;
  font-size: 11px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.mode-list {
  flex: 1;
  overflow-y: auto;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.mode-card {
  padding: 10px 11px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.14);
  background: rgba(15, 23, 42, 0.55);
  cursor: pointer;
  transition: all 0.15s ease;
}

.mode-card:hover {
  border-color: rgba(129, 140, 248, 0.45);
}

.mode-card.selected {
  border-color: #6366f1;
  background: rgba(99, 102, 241, 0.16);
}

.mode-card-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 6px;
}

.mode-title {
  font-size: 12.5px;
  font-weight: 600;
  color: #f1f5f9;
}

.active-badge {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 10px;
  font-weight: 600;
  padding: 2px 6px;
  border-radius: 99px;
  background: rgba(16, 185, 129, 0.2);
  color: #34d399;
  flex-shrink: 0;
}

.mode-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 7px;
}

.mini-tag {
  font-size: 10px;
  padding: 1.5px 6px;
  border-radius: 4px;
  background: rgba(148, 163, 184, 0.12);
  color: #94a3b8;
}

.quick-row {
  margin-top: 8px;
}

.quick-use-btn {
  width: 100%;
  height: 25px;
  border-radius: 6px;
  border: 1px solid rgba(99, 102, 241, 0.35);
  background: rgba(15, 23, 42, 0.8);
  color: #c7d2fe;
  font-size: 11px;
  cursor: pointer;
}

.quick-use-btn:hover {
  background: rgba(99, 102, 241, 0.28);
}

.config-main {
  padding: 14px 18px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 11px;
}

.section-box {
  padding: 11px 13px;
  border-radius: 10px;
  background: rgba(15, 23, 42, 0.55);
  border: 1px solid rgba(148, 163, 184, 0.14);
  display: flex;
  flex-direction: column;
  gap: 9px;
}

.highlight-box {
  border-color: rgba(99, 102, 241, 0.42);
  background: rgba(30, 27, 75, 0.25);
}

.sec-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  font-weight: 700;
  color: #e2e8f0;
}

.grid-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}

.grid-3 {
  display: grid;
  grid-template-columns: 1fr 1fr 1fr;
  gap: 10px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.field span {
  font-size: 11px;
  color: var(--text-secondary);
}

.admin-footer {
  margin-top: auto;
  padding-top: 8px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
}

.footer-left {
  display: flex;
  align-items: center;
  gap: 10px;
}

.save-tip {
  font-size: 12px;
  color: #34d399;
}

.footer-actions {
  display: flex;
  gap: 8px;
}
</style>

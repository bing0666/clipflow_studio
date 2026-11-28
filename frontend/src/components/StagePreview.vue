<script setup lang="ts">
import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { Play, Pause, Download, Film, Layers } from 'lucide-vue-next'
import { useStudioStore } from '../stores/studioStore'

const store = useStudioStore()
const mode = ref<'mp4' | 'canvas'>('mp4')
const isPlaying = ref(false)
const currentIndex = ref(0)
const audioEl = ref<HTMLAudioElement | null>(null)
const mouthOpen = ref(false)
let timer: number | null = null
let mouthTimer: number | null = null

const scenes = computed(() => store.activeProject?.scenes || [])
const currentScene = computed(() => scenes.value[currentIndex.value] || null)
const videoUrl = computed(() => store.activeProject?.finalVideoUrl || '')
const audioProgressSec = ref(0)

const currentSpeakerLabel = computed(() => {
  const s = currentScene.value
  if (!s || !s.speakerKey || s.speakerKey === 'narrator') return ''
  const found = store.activeProject?.characters?.find((c) => c.charKey === s.speakerKey)
  return found?.name || ''
})

const activeClauseText = computed(() => {
  const s = currentScene.value
  if (!s?.narration) return ''
  const clean = s.narration.replace(/[“”"「」『』]/g, '').trim()
  const rawParts = clean
    .split(/(?<=[！？!?])|[，,。；;：:]+/)
    .map((p) => p.trim())
    .filter(Boolean)
  if (rawParts.length <= 1) return clean
  const durSec = Math.max(0.8, (s.durationMs || 3000) / 1000)
  const totalWeight = rawParts.reduce((acc, p) => acc + Math.max(2, p.length) + 0.6, 0)
  const t = isPlaying.value ? audioProgressSec.value : 0
  let cursor = 0
  for (let i = 0; i < rawParts.length; i++) {
    const span = durSec * ((Math.max(2, rawParts[i].length) + 0.6) / totalWeight)
    if (t <= cursor + span || i === rawParts.length - 1) {
      return rawParts[i]
    }
    cursor += span
  }
  return rawParts[0]
})

function onAudioTimeUpdate() {
  if (audioEl.value) {
    audioProgressSec.value = audioEl.value.currentTime || 0
  }
}

watch(
  videoUrl,
  (val) => {
    mode.value = val ? 'mp4' : 'canvas'
  },
  { immediate: true }
)

function stopPlayback() {
  isPlaying.value = false
  mouthOpen.value = false
  audioProgressSec.value = 0
  if (timer) {
    window.clearTimeout(timer)
    timer = null
  }
  if (mouthTimer) {
    window.clearInterval(mouthTimer)
    mouthTimer = null
  }
  if (audioEl.value) {
    audioEl.value.pause()
    audioEl.value.currentTime = 0
  }
}

function playFrom(idx: number) {
  if (!scenes.value.length) return
  stopPlayback()
  currentIndex.value = idx % scenes.value.length
  isPlaying.value = true
  mouthTimer = window.setInterval(() => {
    const s = scenes.value[currentIndex.value]
    if (!isPlaying.value || !s?.talkImageUrl) {
      mouthOpen.value = false
      return
    }
    mouthOpen.value = !mouthOpen.value
  }, 95)
  stepScene()
}

function stepScene() {
  if (!isPlaying.value) return
  audioProgressSec.value = 0
  const s = scenes.value[currentIndex.value]
  if (!s) {
    stopPlayback()
    return
  }
  if (audioEl.value && s.audioUrl) {
    audioEl.value.src = s.audioUrl
    audioEl.value.play().catch(() => {})
  }
  const waitMs = (s.durationMs || 3000) + 200
  timer = window.setTimeout(() => {
    if (currentIndex.value + 1 < scenes.value.length) {
      currentIndex.value++
      stepScene()
    } else {
      stopPlayback()
    }
  }, waitMs)
}

function togglePlay() {
  if (isPlaying.value) {
    stopPlayback()
  } else {
    playFrom(currentIndex.value >= scenes.value.length ? 0 : currentIndex.value)
  }
}

onBeforeUnmount(() => stopPlayback())
</script>

<template>
  <div class="stage-wrap">
    <div class="mode-bar">
      <button class="mode-btn" :class="{ active: mode === 'mp4' }" :disabled="!videoUrl" @click="mode = 'mp4'">
        <Film :size="13" />
        <span>成品视频</span>
      </button>
      <button class="mode-btn" :class="{ active: mode === 'canvas' }" @click="mode = 'canvas'">
        <Layers :size="13" />
        <span>分镜联播</span>
      </button>
    </div>

    <div class="phone-bezel">
      <div class="phone-frame">
        <video
          v-if="mode === 'mp4' && videoUrl"
          :key="videoUrl"
          :src="videoUrl"
          controls
          playsinline
          class="stage-video"
        />

        <div v-else-if="currentScene" class="canvas-stage">
          <video
            v-if="currentScene.videoClipUrl"
            :key="currentScene.videoClipUrl + '-' + isPlaying"
            :src="currentScene.videoClipUrl"
            muted
            loop
            playsinline
            :autoplay="isPlaying"
            class="stage-video"
          />
          <div
            v-else-if="currentScene.imageUrl"
            :key="currentScene.id + '-' + isPlaying"
            class="stage-motion-layer"
            :class="['motion-' + (currentScene.cameraMotion || 'zoom_in'), { animating: isPlaying }]"
          >
            <img :src="currentScene.imageUrl" class="stage-img" />
            <img
              v-if="currentScene.talkImageUrl"
              v-show="isPlaying && mouthOpen"
              :src="currentScene.talkImageUrl"
              class="stage-img stage-img-talk"
            />
          </div>
          <div v-else class="stage-empty">第 {{ currentScene.seq }} 镜尚未生成画面</div>

          <div class="stage-top-meta">
            <span>第 {{ currentScene.seq }} / {{ scenes.length }} 镜</span>
            <span>{{ ((currentScene.durationMs || 3000) / 1000).toFixed(1) }} 秒</span>
          </div>

          <div class="stage-subtitle" :class="{ dialogue: !!currentSpeakerLabel }">
            <span v-if="currentSpeakerLabel" class="speaker-badge">{{ currentSpeakerLabel }}</span>
            <span>{{ activeClauseText }}</span>
          </div>
        </div>

        <div v-else class="stage-empty">
          点击顶部「一键生成视频」即可查看成片
        </div>
      </div>
    </div>

    <audio ref="audioEl" style="display: none" @timeupdate="onAudioTimeUpdate" />

    <div class="stage-actions">
      <template v-if="mode === 'canvas'">
        <button class="btn btn-primary" :disabled="!scenes.length" @click="togglePlay">
          <Pause v-if="isPlaying" :size="13" />
          <Play v-else :size="13" />
          <span>{{ isPlaying ? '暂停播放' : '播放分镜预览' }}</span>
        </button>
        <span class="dur-tag">总长 {{ store.totalDurationSec }} 秒</span>
      </template>
      <template v-else-if="videoUrl">
        <a :href="videoUrl" download class="btn btn-primary" style="text-decoration: none">
          <Download :size="13" />
          <span>下载成品视频 (MP4)</span>
        </a>
        <span class="dur-tag">总长 {{ store.totalDurationSec }} 秒</span>
      </template>
    </div>

    <div v-if="scenes.length" class="mini-strip">
      <button
        v-for="(s, idx) in scenes"
        :key="s.id"
        class="strip-item"
        :class="{ active: idx === currentIndex }"
        @click="mode = 'canvas'; playFrom(idx)"
      >
        <img v-if="s.imageUrl" :src="s.imageUrl" alt="" />
        <span>#{{ s.seq }}</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.stage-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 13px;
}

.mode-bar {
  display: grid;
  grid-template-columns: 1fr 1fr;
  width: 100%;
  background: #060a14;
  padding: 3px;
  gap: 3px;
  border-radius: 9px;
  border: 1px solid rgba(148, 163, 184, 0.12);
}

.mode-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 28px;
  border: none;
  border-radius: 6.5px;
  background: transparent;
  color: var(--text-secondary);
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
}

.mode-btn.active {
  background: linear-gradient(180deg, #1b2642 0%, #141d34 100%);
  color: #fff;
  font-weight: 600;
}

.mode-btn:disabled {
  opacity: 0.38;
  cursor: not-allowed;
}

.phone-bezel {
  padding: 5px;
  border-radius: 24px;
  background: linear-gradient(160deg, rgba(148, 163, 184, 0.25), rgba(30, 41, 59, 0.4));
  box-shadow: 0 22px 48px rgba(0, 0, 0, 0.65);
}

.phone-frame {
  width: 240px;
  aspect-ratio: 9 / 16;
  border-radius: 19px;
  overflow: hidden;
  background: #040710;
  position: relative;
}

.stage-video {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.canvas-stage {
  width: 100%;
  height: 100%;
  position: relative;
  overflow: hidden;
}

.stage-motion-layer {
  width: 100%;
  height: 100%;
  position: relative;
}

.stage-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.stage-img-talk {
  position: absolute;
  inset: 0;
}

.stage-motion-layer.animating.motion-zoom_in {
  animation: zoomIn 4s linear forwards;
}

.stage-motion-layer.animating.motion-zoom_out {
  animation: zoomOut 4s linear forwards;
}

.stage-motion-layer.animating.motion-pan_left {
  animation: panLeft 4s linear forwards;
}

.stage-motion-layer.animating.motion-pan_right {
  animation: panRight 4s linear forwards;
}

@keyframes zoomIn {
  from { transform: scale(1); }
  to { transform: scale(1.14); }
}
@keyframes zoomOut {
  from { transform: scale(1.14); }
  to { transform: scale(1); }
}
@keyframes panLeft {
  from { transform: scale(1.1) translateX(3%); }
  to { transform: scale(1.1) translateX(-3%); }
}
@keyframes panRight {
  from { transform: scale(1.1) translateX(-3%); }
  to { transform: scale(1.1) translateX(3%); }
}

.stage-top-meta {
  position: absolute;
  top: 10px;
  left: 10px;
  right: 10px;
  display: flex;
  justify-content: space-between;
  font-size: 10.5px;
  padding: 4px 8px;
  border-radius: 6px;
  background: rgba(6, 9, 19, 0.65);
  backdrop-filter: blur(8px);
  color: #e2e8f0;
}

.stage-subtitle {
  position: absolute;
  left: 12px;
  right: 12px;
  bottom: 32px;
  padding: 9px 11px 8px;
  border-radius: 10px;
  background: rgba(6, 9, 19, 0.82);
  backdrop-filter: blur(8px);
  border: 1px solid rgba(255, 255, 255, 0.12);
  color: #fff;
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.45;
  text-align: center;
}

.stage-subtitle.dialogue {
  border-color: rgba(251, 191, 36, 0.38);
  color: #fef3c7;
}

.speaker-badge {
  position: absolute;
  top: -11px;
  left: 10px;
  padding: 1px 8px;
  border-radius: 999px;
  background: #6366f1;
  color: #fff;
  font-size: 10px;
  font-weight: 700;
}

.stage-empty {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 22px;
  font-size: 12px;
  color: var(--text-secondary);
}

.stage-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
}

.dur-tag {
  font-size: 11.5px;
  color: var(--text-secondary);
  background: rgba(15, 23, 42, 0.6);
  padding: 4px 9px;
  border-radius: 6px;
  border: 1px solid var(--border-subtle);
}

.mini-strip {
  display: flex;
  gap: 6px;
  width: 100%;
  overflow-x: auto;
  padding-bottom: 4px;
}

.strip-item {
  width: 46px;
  flex-shrink: 0;
  background: #0a101f;
  border: 1px solid var(--border-subtle);
  border-radius: 7px;
  padding: 3px;
  color: #94a3b8;
  font-size: 10px;
  font-weight: 600;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 3px;
}

.strip-item.active {
  border-color: var(--accent);
  background: rgba(99, 102, 241, 0.16);
  color: #fff;
}

.strip-item img {
  width: 100%;
  aspect-ratio: 9 / 16;
  object-fit: cover;
  border-radius: 4px;
}
</style>

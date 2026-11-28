<script setup lang="ts">
import { computed } from 'vue'
import { Handle, Position } from '@vue-flow/core'
import {
  FileText,
  Scissors,
  Users,
  MessageSquareText,
  Clapperboard,
  Image as ImageIcon,
  Video,
  Film,
  Play,
  CheckCircle2,
  Loader2,
  AlertCircle,
  Zap,
  X
} from 'lucide-vue-next'
import type { NodeDataPayload, WorkflowNodeType } from '../types/studio'
import { useStudioStore } from '../stores/studioStore'

const props = defineProps<{
  id: string
  data: NodeDataPayload
  selected?: boolean
}>()

const store = useStudioStore()

const nodeType = computed<WorkflowNodeType>(() => props.data.nodeType || 'TEXT_INPUT')

const metaMap: Record<WorkflowNodeType, { badge: string; accent: string }> = {
  TEXT_INPUT: { badge: '输入起点', accent: '#38bdf8' },
  CHUNK: { badge: '分段记忆', accent: '#a855f7' },
  CHARACTER_BIBLE: { badge: '资产选择', accent: '#f59e0b' },
  SCRIPT: { badge: '剧本台词', accent: '#ec4899' },
  STORYBOARD: { badge: '导演质检', accent: '#6366f1' },
  MEDIA_BATCH: { badge: '生图配音', accent: '#10b981' },
  VIDEO_MOTION: { badge: '动态画面', accent: '#06b6d4' },
  BGM_MIX: { badge: '配乐', accent: '#8b5cf6' },
  COVER_GEN: { badge: '封面', accent: '#eab308' },
  COMPOSE: { badge: '合成成片', accent: '#f43f5e' }
}

const meta = computed(() => metaMap[nodeType.value] || metaMap.TEXT_INPUT)

const configTag = computed(() => {
  const cfg = props.data?.config || {}
  if (nodeType.value === 'VIDEO_MOTION') {
    const m = String(cfg.motionEngine || 'auto')
    if (m === 'cloud_i2v') return '真动态画面'
    if (m === 'local_lipsync') return '本机口型同步'
    if (m === 'static_kenburns') return '纯静态运镜'
    return '跟随全局方式'
  }
  return ''
})

const previewThumbs = computed(() => {
  if (nodeType.value !== 'MEDIA_BATCH' || !store.activeProject?.scenes) return []
  return store.activeProject.scenes.filter((s) => s.imageUrl).slice(0, 4)
})

const characterChips = computed(() => {
  if (nodeType.value !== 'CHARACTER_BIBLE' || !store.activeProject?.characters) return []
  return store.activeProject.characters.slice(0, 4)
})

function handleRerunFromHere(e: MouseEvent) {
  e.stopPropagation()
  store.runWorkflow(props.id, false)
}

function handleRemoveNode(e: MouseEvent) {
  e.stopPropagation()
  if (store.isRunning) return
  store.removeNodeFromCanvas(props.id)
}
</script>

<template>
  <div
    class="studio-node"
    :class="{
      'is-selected': selected || store.selectedNodeId === id,
      'is-running': data.status === 'RUNNING',
      'is-done': data.status === 'DONE',
      'is-failed': data.status === 'FAILED'
    }"
    :style="{ '--node-accent': meta.accent }"
  >
    <Handle
      v-if="nodeType !== 'TEXT_INPUT'"
      id="in"
      type="target"
      :position="Position.Left"
      class="node-handle"
    />

    <div class="node-header">
      <div class="node-title-wrap">
        <span class="node-icon">
          <FileText v-if="nodeType === 'TEXT_INPUT'" :size="13" />
          <Scissors v-else-if="nodeType === 'CHUNK'" :size="13" />
          <Users v-else-if="nodeType === 'CHARACTER_BIBLE'" :size="13" />
          <MessageSquareText v-else-if="nodeType === 'SCRIPT'" :size="13" />
          <Clapperboard v-else-if="nodeType === 'STORYBOARD'" :size="13" />
          <ImageIcon v-else-if="nodeType === 'MEDIA_BATCH'" :size="13" />
          <Video v-else-if="nodeType === 'VIDEO_MOTION'" :size="13" />
          <Film v-else :size="13" />
        </span>
        <span class="node-title">{{ data.label }}</span>
      </div>
      <div class="node-head-right">
        <span class="node-badge">{{ meta.badge }}</span>
        <button
          v-if="nodeType !== 'TEXT_INPUT'"
          type="button"
          class="node-del-btn"
          title="从画布移除此节点"
          @click="handleRemoveNode"
        >
          <X :size="11" />
        </button>
      </div>
    </div>

    <div class="node-body">
      <p class="node-summary">{{ data.summary || '待运行' }}</p>

      <div v-if="configTag" class="chip-row">
        <span class="cfg-chip">{{ configTag }}</span>
      </div>

      <!-- 角色记忆胶囊预览 -->
      <div v-if="characterChips.length" class="chip-row">
        <span v-for="c in characterChips" :key="c.id" class="char-chip">
          {{ c.name }}
        </span>
      </div>

      <!-- 分镜缩略图预览条 -->
      <div v-if="previewThumbs.length" class="thumb-row">
        <div v-for="s in previewThumbs" :key="s.id" class="thumb-cell">
          <img :src="s.imageUrl" :alt="`分镜 ${s.seq}`" class="scene-thumb" />
          <span class="thumb-idx">#{{ s.seq }}</span>
        </div>
      </div>
    </div>

    <div class="node-footer">
      <span class="status-pill" :class="[data.status.toLowerCase(), { cached: data.cached }]">
        <Loader2 v-if="data.status === 'RUNNING'" :size="11" class="spin" />
        <Zap v-else-if="data.cached" :size="11" />
        <CheckCircle2 v-else-if="data.status === 'DONE'" :size="11" />
        <AlertCircle v-else-if="data.status === 'FAILED'" :size="11" />
        <span v-else class="idle-dot" />
        <span>
          {{
            data.status === 'RUNNING'
              ? '运行中'
              : data.cached
                ? '命中缓存'
                : data.status === 'DONE'
                  ? '已完成'
                  : data.status === 'FAILED'
                    ? '执行异常'
                    : '待命'
          }}
        </span>
      </span>

      <button
        class="rerun-btn"
        :disabled="store.isRunning"
        title="仅从当前节点向下游增量重跑"
        @click="handleRerunFromHere"
      >
        <Play :size="10" />
        <span>重跑下游</span>
      </button>
    </div>

    <Handle
      v-if="nodeType !== 'COMPOSE'"
      id="out"
      type="source"
      :position="Position.Right"
      class="node-handle"
    />
  </div>
</template>

<style scoped>
.studio-node {
  width: 256px;
  background: linear-gradient(180deg, rgba(21, 30, 52, 0.95) 0%, rgba(13, 19, 35, 0.96) 100%);
  backdrop-filter: blur(14px);
  border: 1px solid rgba(148, 163, 184, 0.18);
  border-radius: 13px;
  box-shadow:
    0 12px 32px rgba(0, 0, 0, 0.5),
    inset 0 1px 0 rgba(255, 255, 255, 0.06);
  overflow: visible;
  transition: border-color 0.2s ease, box-shadow 0.2s ease, transform 0.16s ease;
}

.studio-node:hover {
  border-color: color-mix(in srgb, var(--node-accent) 50%, rgba(148, 163, 184, 0.3));
  transform: translateY(-1px);
}

.studio-node.is-selected {
  border-color: var(--node-accent);
  box-shadow:
    0 0 0 2px color-mix(in srgb, var(--node-accent) 35%, transparent),
    0 16px 38px rgba(0, 0, 0, 0.62);
}

.studio-node.is-running {
  border-color: #38bdf8;
  box-shadow:
    0 0 0 2px rgba(56, 189, 248, 0.28),
    0 0 26px rgba(56, 189, 248, 0.32);
}

.studio-node.is-failed {
  border-color: #f43f5e;
}

.node-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 9px 11px;
  border-radius: 12px 12px 0 0;
  background: linear-gradient(
    90deg,
    color-mix(in srgb, var(--node-accent) 16%, transparent) 0%,
    rgba(15, 23, 42, 0.2) 100%
  );
  border-bottom: 1px solid rgba(148, 163, 184, 0.11);
}

.node-title-wrap {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}

.node-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 23px;
  height: 23px;
  border-radius: 6px;
  background: color-mix(in srgb, var(--node-accent) 20%, rgba(15, 23, 42, 0.8));
  border: 1px solid color-mix(in srgb, var(--node-accent) 35%, transparent);
  color: var(--node-accent);
  flex-shrink: 0;
}

.node-title {
  font-size: 12.5px;
  font-weight: 600;
  color: #f8fafc;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.node-badge {
  font-size: 10px;
  font-weight: 600;
  color: color-mix(in srgb, var(--node-accent) 88%, #ffffff);
  background: rgba(8, 13, 24, 0.72);
  border: 1px solid rgba(148, 163, 184, 0.14);
  padding: 2px 6px;
  border-radius: 5px;
  flex-shrink: 0;
}

.node-head-right {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.node-del-btn {
  opacity: 0;
  width: 19px;
  height: 19px;
  border-radius: 5px;
  border: none;
  background: rgba(244, 63, 94, 0.16);
  color: #fda4af;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.studio-node:hover .node-del-btn {
  opacity: 0.9;
}

.node-del-btn:hover {
  opacity: 1 !important;
  background: rgba(244, 63, 94, 0.35);
  color: #fff;
}

.node-body {
  padding: 10px 11px;
}

.node-summary {
  font-size: 11.5px;
  line-height: 1.48;
  color: #cbd5e1;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 8px;
}

.cfg-chip {
  font-size: 10px;
  font-weight: 600;
  padding: 1.5px 7px;
  border-radius: 99px;
  background: color-mix(in srgb, var(--node-accent) 16%, transparent);
  color: color-mix(in srgb, var(--node-accent) 90%, #fff);
  border: 1px solid color-mix(in srgb, var(--node-accent) 32%, transparent);
}

.char-chip {
  font-size: 10.5px;
  font-weight: 500;
  padding: 1.5px 7px;
  border-radius: 99px;
  background: rgba(245, 158, 11, 0.14);
  color: #fcd34d;
  border: 1px solid rgba(245, 158, 11, 0.26);
}

.thumb-row {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 5px;
  margin-top: 9px;
}

.thumb-cell {
  position: relative;
  border-radius: 6px;
  overflow: hidden;
  border: 1px solid rgba(148, 163, 184, 0.2);
  background: #060913;
}

.scene-thumb {
  width: 100%;
  aspect-ratio: 9 / 16;
  object-fit: cover;
  display: block;
}

.thumb-idx {
  position: absolute;
  bottom: 2px;
  right: 3px;
  font-size: 9px;
  font-weight: 700;
  padding: 0 3px;
  border-radius: 3px;
  background: rgba(0, 0, 0, 0.68);
  color: #e2e8f0;
}

.node-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 7px 11px;
  border-radius: 0 0 12px 12px;
  background: rgba(7, 11, 21, 0.55);
  border-top: 1px solid rgba(148, 163, 184, 0.09);
}

.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  font-weight: 500;
  color: #94a3b8;
}

.idle-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #475569;
}

.status-pill.done {
  color: #34d399;
}

.status-pill.cached {
  color: #fbbf24;
}

.status-pill.running {
  color: #38bdf8;
}

.status-pill.failed {
  color: #fb7185;
}

.rerun-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10.5px;
  font-weight: 500;
  padding: 3px 8px;
  border-radius: 6px;
  border: 1px solid rgba(148, 163, 184, 0.18);
  background: rgba(25, 37, 64, 0.65);
  color: #cbd5e1;
  cursor: pointer;
}

.rerun-btn:hover:not(:disabled) {
  border-color: var(--node-accent);
  background: color-mix(in srgb, var(--node-accent) 22%, rgba(15, 23, 42, 0.9));
  color: #fff;
}

.rerun-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.node-handle {
  width: 10px !important;
  height: 10px !important;
  background: var(--node-accent) !important;
  border: 2px solid #0b101d !important;
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--node-accent) 30%, transparent);
}

.spin {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}
</style>

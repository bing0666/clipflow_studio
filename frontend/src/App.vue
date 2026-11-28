<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { VueFlow, useVueFlow } from '@vue-flow/core'
import { Background, BackgroundVariant } from '@vue-flow/background'
import { Controls } from '@vue-flow/controls'
import type { Connection, EdgeMouseEvent } from '@vue-flow/core'
import {
  Sparkles,
  Play,
  Square,
  RotateCcw,
  Save,
  Plus,
  X,
  ChevronDown,
  Check,
  Trash2,
  PanelRightClose,
  PanelRightOpen,
  Maximize2,
  SlidersHorizontal,
  Users
} from 'lucide-vue-next'
import { useStudioStore } from './stores/studioStore'
import { studioApi } from './api/studioApi'
import WorkflowNode from './components/WorkflowNode.vue'
import InspectorPanel from './components/InspectorPanel.vue'
import ModelAdminModal from './components/ModelAdminModal.vue'
import AssetManagerModal from './components/AssetManagerModal.vue'
import type { AiModeStoreState, WorkflowNodeType } from './types/studio'

const store = useStudioStore()
const { fitView } = useVueFlow()

const showNewModal = ref(false)
const showAdminModal = ref(false)
const showNodePalette = ref(false)
const showProjectMenu = ref(false)
const showInspector = ref(true)
const menuWrapRef = ref<HTMLElement | null>(null)
const activeModeLabel = ref('加载配置...')
const shellStyle = ref<Record<string, string>>({})

/**
 * 同步浏览器可视视口（VisualViewport）：
 * 若用户在画布外误触 Mac 触控板双指捏合放大（visualViewport.scale > 1），
 * 自动将工作台吸附回当前真实可视窗口边界内，彻底消除左右两侧品牌图标与运行按钮被裁切的问题。
 */
function syncVisualViewport() {
  window.scrollTo(0, 0)
  document.documentElement.scrollLeft = 0
  document.body.scrollLeft = 0
  const appRoot = document.getElementById('app')
  if (appRoot) {
    appRoot.scrollLeft = 0
  }

  const vv = window.visualViewport
  if (vv && (vv.scale > 1.01 || Math.abs(vv.offsetLeft) > 0.5 || Math.abs(vv.offsetTop) > 0.5)) {
    shellStyle.value = {
      left: `${vv.offsetLeft}px`,
      top: `${vv.offsetTop}px`,
      width: `${vv.width}px`,
      height: `${vv.height}px`
    }
  } else {
    shellStyle.value = {}
  }
}

/**
 * 拦截顶栏与侧栏区域的触控板双指放大手势（保留画布内部 VueFlow 自由缩放，并允许双指缩小恢复 100%）。
 */
function preventAccidentalShellPinch(e: WheelEvent) {
  if (!e.ctrlKey) return
  const target = e.target as Element | null
  if (target?.closest?.('.vue-flow__pane')) return
  const currentScale = window.visualViewport?.scale ?? 1
  if (currentScale <= 1.01 || e.deltaY < 0) {
    e.preventDefault()
  }
}

// 可自由添加的核心节点组件库（已去除 BGM 与封面节点，全中文说明）
const paletteItems: Array<{
  type: WorkflowNodeType
  title: string
  desc: string
  color: string
}> = [
  { type: 'CHUNK', title: '智能分段与剧情记忆', desc: '长文无损分段与跨幕滚动记忆摘要', color: '#a855f7' },
  { type: 'CHARACTER_BIBLE', title: '角色与旁白选择', desc: '从资产管理库切换旁白与参演角色', color: '#f59e0b' },
  { type: 'SCRIPT', title: '多角色剧本改编', desc: '将正文改编为多角色对白与旁白台词', color: '#ec4899' },
  { type: 'STORYBOARD', title: '分镜导演质检', desc: '质检运镜多样性并注入角色外貌记忆', color: '#6366f1' },
  { type: 'MEDIA_BATCH', title: '分镜生图与配音', desc: '并发生成竖屏原画与多角色中文配音', color: '#10b981' },
  { type: 'VIDEO_MOTION', title: '动态画面驱动', desc: '独立控制图生视频全动态或口型同步', color: '#06b6d4' },
  { type: 'COMPOSE', title: '竖屏成片合成', desc: '可拉多条分支对比不同动态方式成片', color: '#f43f5e' }
]

function onModesUpdated(state: AiModeStoreState) {
  const active = state.profiles.find((p) => p.modeId === state.activeModeId)
  activeModeLabel.value = active ? active.modeName.replace(/^方式[一二三四五六]：/, '') : '模型配置'
}

const newForm = ref({
  title: '',
  category: 'COMIC_DRAMA',
  stylePreset: 'anime_cel',
  aspectRatio: '9:16',
  sourceText: ''
})

const categoryLabelMap: Record<string, string> = {
  COMIC_DRAMA: '漫剧',
  NOVEL_PROMO: '推文',
  SCIENCE: '科普'
}

const activeCategoryLabel = computed(() => {
  const cat = store.activeProject?.category || 'COMIC_DRAMA'
  return categoryLabelMap[cat] || '漫剧'
})

function handleOutsideClick(e: MouseEvent) {
  if (showProjectMenu.value && menuWrapRef.value && !menuWrapRef.value.contains(e.target as Node)) {
    showProjectMenu.value = false
  }
}

onMounted(async () => {
  document.addEventListener('mousedown', handleOutsideClick)
  window.addEventListener('resize', syncVisualViewport)
  window.addEventListener('wheel', preventAccidentalShellPinch, { passive: false })
  window.visualViewport?.addEventListener('resize', syncVisualViewport)
  window.visualViewport?.addEventListener('scroll', syncVisualViewport)
  syncVisualViewport()

  await Promise.all([
    store.loadAssets().catch(() => {}),
    store.loadProjects(),
    studioApi.getModes().then(onModesUpdated).catch(() => {})
  ])
  setTimeout(() => fitView({ padding: 0.16 }), 160)
})

onBeforeUnmount(() => {
  document.removeEventListener('mousedown', handleOutsideClick)
  window.removeEventListener('resize', syncVisualViewport)
  window.removeEventListener('wheel', preventAccidentalShellPinch)
  window.visualViewport?.removeEventListener('resize', syncVisualViewport)
  window.visualViewport?.removeEventListener('scroll', syncVisualViewport)
})

function onNodeClick(evt: { node: { id: string } }) {
  store.selectedEdgeId = null
  store.selectedNodeId = evt.node.id
  store.inspectorTab = 'inspector'
  if (!showInspector.value) {
    showInspector.value = true
  }
}

function onConnect(conn: Connection) {
  if (conn.source && conn.target) {
    store.connectNodes(conn.source, conn.target, conn.sourceHandle || 'out', conn.targetHandle || 'in')
  }
}

function onEdgeClick(evt: EdgeMouseEvent) {
  store.selectedEdgeId = evt.edge.id
}

function onPaneClick() {
  store.selectedEdgeId = null
  showNodePalette.value = false
}

async function chooseProject(id: string) {
  showProjectMenu.value = false
  if (id && id !== store.activeProject?.id) {
    await store.selectProject(id)
    setTimeout(() => fitView({ padding: 0.16 }), 120)
  }
}

async function handleDeleteProject(id: string, e: MouseEvent) {
  e.stopPropagation()
  if (store.projects.length <= 1) {
    store.showToast?.('至少保留一个工作流项目', 'info')
    return
  }
  await store.deleteProject(id)
  setTimeout(() => fitView({ padding: 0.16 }), 120)
}

async function submitNewProject() {
  if (!newForm.value.title.trim() || !newForm.value.sourceText.trim()) return
  await store.createProject({ ...newForm.value })
  showNewModal.value = false
  newForm.value.title = ''
  newForm.value.sourceText = ''
  setTimeout(() => fitView({ padding: 0.16 }), 150)
}
</script>

<template>
  <div class="studio-shell" :style="shellStyle">
    <!-- 顶部全中文导航栏 -->
    <header class="topbar">
      <div class="topbar-left">
        <div class="brand">
          <div class="brand-logo"><Sparkles :size="15" /></div>
          <div class="brand-text">
            <span class="brand-name">ClipFlow</span>
            <span class="brand-badge">STUDIO</span>
          </div>
        </div>

        <div class="divider-v" />

        <div ref="menuWrapRef" class="project-switcher">
          <button
            type="button"
            class="switcher-trigger"
            :class="{ open: showProjectMenu }"
            @click="showProjectMenu = !showProjectMenu"
          >
            <span class="cat-pill">{{ activeCategoryLabel }}</span>
            <span class="proj-title">{{ store.activeProject?.title || '选择项目...' }}</span>
            <ChevronDown :size="14" class="chevron" />
          </button>

          <transition name="pop">
            <div v-if="showProjectMenu" class="switcher-menu">
              <div class="menu-header">工作流项目列表 ({{ store.projects.length }})</div>
              <div class="menu-scroll">
                <div
                  v-for="p in store.projects"
                  :key="p.id"
                  class="menu-item"
                  :class="{ active: p.id === store.activeProject?.id }"
                  @click="chooseProject(p.id)"
                >
                  <Check :size="13" class="check-icon" />
                  <span class="item-cat">{{ categoryLabelMap[p.category] || '漫剧' }}</span>
                  <span class="item-title">{{ p.title }}</span>
                  <button
                    v-if="store.projects.length > 1"
                    type="button"
                    class="item-del"
                    title="删除该项目"
                    @click="handleDeleteProject(p.id, $event)"
                  >
                    <Trash2 :size="12" />
                  </button>
                </div>
              </div>
              <div class="menu-footer">
                <button
                  type="button"
                  class="menu-new-btn"
                  @click="showProjectMenu = false; showNewModal = true"
                >
                  <Plus :size="13" /> 新建漫剧 / 科普项目
                </button>
              </div>
            </div>
          </transition>
        </div>

        <button class="btn" title="新建项目" @click="showNewModal = true">
          <Plus :size="14" />
          <span class="hide-narrow">新建</span>
        </button>
      </div>

      <div class="actions">
        <button
          class="btn asset-mgr-btn"
          title="管理全局角色形象与旁白音色资产库"
          @click="store.showAssetModal = true"
        >
          <Users :size="13" />
          <span>资产管理</span>
        </button>

        <button
          class="btn mode-switch-btn"
          title="打开出片方式与多模型通道管理"
          @click="showAdminModal = true"
        >
          <SlidersHorizontal :size="13" />
          <span class="mode-pill-dot" />
          <span class="mode-btn-text">{{ activeModeLabel }}</span>
        </button>

        <button
          class="btn"
          title="画布居中对齐"
          @click="fitView({ padding: 0.16, duration: 300 })"
        >
          <Maximize2 :size="13" />
          <span class="hide-compact">居中</span>
        </button>

        <button
          class="btn"
          :disabled="store.isSaving || !store.activeProject"
          title="保存画布布局与配置"
          @click="store.saveCurrentGraph()"
        >
          <Save :size="13" />
          <span class="hide-narrow">保存画布</span>
        </button>

        <button
          class="btn"
          :disabled="store.isRunning || !store.activeProject"
          title="忽略历史缓存，全流程重新生成"
          @click="store.runWorkflow(undefined, true)"
        >
          <RotateCcw :size="13" />
          <span class="hide-narrow">强制重跑</span>
        </button>

        <button
          v-if="store.isRunning"
          class="btn btn-danger-ghost"
          @click="store.cancelCurrentRun()"
        >
          <Square :size="13" />
          <span>停止</span>
        </button>

        <button
          class="btn btn-primary run-cta"
          :disabled="store.isRunning || !store.activeProject"
          @click="store.runWorkflow(undefined, false)"
        >
          <Play :size="13" />
          <span>{{ store.isRunning ? '执行中...' : '运行全图' }}</span>
        </button>

        <div class="divider-v" />

        <button
          class="btn btn-icon-only"
          :title="showInspector ? '收起右侧面板' : '展开右侧面板'"
          @click="showInspector = !showInspector"
        >
          <PanelRightClose v-if="showInspector" :size="15" />
          <PanelRightOpen v-else :size="15" />
        </button>
      </div>
    </header>

    <!-- 主工作区：左侧无限节点画布（无右下角小地图） + 右侧检查器 -->
    <main class="workspace">
      <div class="canvas-pane">
        <div class="canvas-ambient-glow" />

        <VueFlow
          v-model:nodes="store.nodes"
          v-model:edges="store.edges"
          :default-viewport="{ x: 36, y: 80, zoom: 0.8 }"
          :min-zoom="0.25"
          :max-zoom="1.75"
          @node-click="onNodeClick"
          @connect="onConnect"
          @edge-click="onEdgeClick"
          @pane-click="onPaneClick"
        >
          <Background
            :variant="BackgroundVariant.Dots"
            pattern-color="rgba(148, 163, 184, 0.2)"
            :gap="22"
            :size="1.25"
          />
          <Controls position="bottom-left" />

          <template #node-studio="nodeProps">
            <WorkflowNode v-bind="nodeProps" />
          </template>
        </VueFlow>

        <!-- 左上角自由画布工具条：节点统计 + 添加节点组件库 + 连线断开 -->
        <div v-if="store.activeProject" class="canvas-top-tools">
          <div class="canvas-hud">
            <span class="hud-dot" :class="{ running: store.isRunning }" />
            <span>{{ store.nodes.length }} 节点 · {{ store.edges.length }} 连线</span>
            <span class="hud-sep">·</span>
            <span>{{ store.activeProject.scenes.length }} 镜</span>
            <span class="hud-sep">·</span>
            <span>{{ store.totalDurationSec }} 秒</span>
          </div>

          <button
            type="button"
            class="palette-trigger-btn"
            :class="{ active: showNodePalette }"
            @click="showNodePalette = !showNodePalette"
          >
            <Plus :size="13" />
            <span>添加节点</span>
          </button>

          <button
            v-if="store.selectedEdgeId"
            type="button"
            class="edge-del-pill"
            @click="store.removeEdgeFromCanvas(store.selectedEdgeId)"
          >
            <Trash2 :size="12" />
            <span>断开选中连线</span>
          </button>

          <!-- 可插拔核心节点组件库面板 -->
          <transition name="pop">
            <div v-if="showNodePalette" class="node-palette-drawer">
              <div class="palette-head">
                <span>自由编排节点组件库</span>
                <span class="palette-hint">点击添加 · 拖拽右侧圆点自由连线</span>
              </div>

              <div class="palette-grid">
                <button
                  v-for="item in paletteItems"
                  :key="item.type"
                  type="button"
                  class="palette-card"
                  @click="store.addNodeToCanvas(item.type); showNodePalette = false"
                >
                  <span class="p-dot" :style="{ background: item.color }" />
                  <div class="p-info">
                    <span class="p-title">{{ item.title }}</span>
                    <span class="p-desc">{{ item.desc }}</span>
                  </div>
                </button>
              </div>
            </div>
          </transition>
        </div>

        <!-- 顶部悬浮提示条 -->
        <transition name="toast-fade">
          <div v-if="store.toastMessage" class="toast" :class="store.toastType">
            {{ store.toastMessage }}
          </div>
        </transition>
      </div>

      <InspectorPanel v-show="showInspector" />
    </main>

    <!-- 新建项目弹窗 -->
    <div v-if="showNewModal" class="modal-mask" @click.self="showNewModal = false">
      <div class="modal-card">
        <div class="modal-head">
          <div>
            <h3>新建漫剧 / 科普项目</h3>
            <p class="modal-sub">自动初始化无限节点工作流画布与角色剧情记忆库</p>
          </div>
          <button class="icon-close" @click="showNewModal = false"><X :size="16" /></button>
        </div>
        <div class="modal-body">
          <label class="m-field">
            <span>项目标题</span>
            <input v-model="newForm.title" placeholder="例如：家常美食治愈短片 / 废材少年逆袭第1集" />
          </label>
          <div class="m-row">
            <label class="m-field">
              <span>内容类型</span>
              <select v-model="newForm.category">
                <option value="COMIC_DRAMA">漫剧短片</option>
                <option value="NOVEL_PROMO">小说推文</option>
                <option value="SCIENCE">科普解说</option>
              </select>
            </label>
            <label class="m-field">
              <span>全局画风预设</span>
              <select v-model="newForm.stylePreset">
                <option value="anime_cel">日漫清新画风</option>
                <option value="guofeng_ink">唯美国风插画</option>
                <option value="cyberpunk">都市霓虹夜景</option>
                <option value="science_flat">现代科普插画</option>
              </select>
            </label>
          </div>
          <label class="m-field">
            <span>原始文案（小说章节或解说正文）</span>
            <textarea v-model="newForm.sourceText" rows="7" placeholder="粘贴小说故事、解说词或日常文案..." />
          </label>
        </div>
        <div class="modal-foot">
          <button class="btn" @click="showNewModal = false">取消</button>
          <button class="btn btn-primary" @click="submitNewProject">创建并初始化画布</button>
        </div>
      </div>
    </div>

    <ModelAdminModal
      :visible="showAdminModal"
      @close="showAdminModal = false"
      @updated="onModesUpdated"
    />

    <AssetManagerModal
      :visible="store.showAssetModal"
      @close="store.showAssetModal = false"
    />
  </div>
</template>

<style scoped>
.studio-shell {
  position: fixed;
  inset: 0;
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--bg-canvas);
  overflow: hidden;
  container-type: inline-size;
}

.topbar {
  width: 100%;
  height: 52px;
  padding: 0 14px;
  background: rgba(11, 16, 29, 0.92);
  backdrop-filter: blur(16px);
  border-bottom: 1px solid var(--border-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-shrink: 0;
  min-width: 0;
  overflow: visible;
  position: relative;
  z-index: 60;
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 1;
}

.brand {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.brand-logo {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  background: linear-gradient(135deg, #6366f1 0%, #ec4899 100%);
  box-shadow: 0 4px 12px rgba(99, 102, 241, 0.4);
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
}

.brand-text {
  display: flex;
  align-items: center;
  gap: 5px;
}

.brand-name {
  font-size: 14px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: #f8fafc;
}

.brand-badge {
  font-size: 9.5px;
  font-weight: 700;
  letter-spacing: 0.06em;
  padding: 1.5px 5px;
  border-radius: 4px;
  background: rgba(99, 102, 241, 0.16);
  color: #a5b4fc;
  border: 1px solid rgba(99, 102, 241, 0.28);
}

.divider-v {
  width: 1px;
  height: 18px;
  background: var(--border-subtle);
  flex-shrink: 0;
}

.project-switcher {
  position: relative;
  min-width: 0;
  max-width: 280px;
  flex: 1;
}

.switcher-trigger {
  width: 100%;
  height: 32px;
  padding: 0 10px 0 8px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: rgba(15, 23, 42, 0.75);
  color: var(--text-primary);
  display: flex;
  align-items: center;
  gap: 7px;
  cursor: pointer;
}

.switcher-trigger:hover,
.switcher-trigger.open {
  border-color: rgba(129, 140, 248, 0.5);
  background: rgba(22, 32, 56, 0.9);
}

.cat-pill {
  font-size: 10.5px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(99, 102, 241, 0.18);
  color: #a5b4fc;
  flex-shrink: 0;
}

.proj-title {
  font-size: 12.5px;
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  flex: 1;
  text-align: left;
}

.chevron {
  color: var(--text-secondary);
  flex-shrink: 0;
  transition: transform 0.18s ease;
}

.switcher-trigger.open .chevron {
  transform: rotate(180deg);
  color: #a5b4fc;
}

.switcher-menu {
  position: absolute;
  top: calc(100% + 6px);
  left: 0;
  width: 310px;
  background: rgba(13, 20, 38, 0.97);
  backdrop-filter: blur(20px);
  border: 1px solid rgba(148, 163, 184, 0.22);
  border-radius: 11px;
  box-shadow: 0 20px 48px rgba(0, 0, 0, 0.72);
  overflow: hidden;
  z-index: 120;
}

.menu-header {
  padding: 8px 12px 6px;
  font-size: 11px;
  font-weight: 600;
  color: var(--text-muted);
  border-bottom: 1px solid rgba(148, 163, 184, 0.08);
}

.menu-scroll {
  max-height: 240px;
  overflow-y: auto;
  padding: 5px;
}

.menu-item {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 7px 8px;
  border-radius: 7px;
  font-size: 12.5px;
  color: #cbd5e1;
  cursor: pointer;
}

.menu-item:hover {
  background: rgba(99, 102, 241, 0.14);
  color: #ffffff;
}

.menu-item.active {
  background: rgba(99, 102, 241, 0.2);
  color: #ffffff;
  font-weight: 600;
}

.check-icon {
  opacity: 0;
  color: #818cf8;
  flex-shrink: 0;
}

.menu-item.active .check-icon {
  opacity: 1;
}

.item-cat {
  font-size: 10px;
  padding: 1px 5px;
  border-radius: 4px;
  background: rgba(148, 163, 184, 0.12);
  color: #94a3b8;
  flex-shrink: 0;
}

.item-title {
  flex: 1;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.item-del {
  opacity: 0;
  border: none;
  background: transparent;
  color: #94a3b8;
  padding: 3px;
  border-radius: 5px;
  cursor: pointer;
  display: inline-flex;
}

.menu-item:hover .item-del {
  opacity: 0.85;
}

.item-del:hover {
  opacity: 1 !important;
  background: rgba(244, 63, 94, 0.2);
  color: #fda4af;
}

.menu-footer {
  padding: 5px;
  border-top: 1px solid rgba(148, 163, 184, 0.1);
  background: rgba(8, 13, 24, 0.6);
}

.menu-new-btn {
  width: 100%;
  height: 30px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: #a5b4fc;
  font-size: 12px;
  font-weight: 500;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  cursor: pointer;
}

.menu-new-btn:hover {
  background: rgba(99, 102, 241, 0.16);
}

.actions {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-shrink: 0;
}

.btn-icon-only {
  width: 32px;
  padding: 0;
}

.run-cta {
  padding: 0 13px;
}

.asset-mgr-btn {
  border-color: rgba(245, 158, 11, 0.42);
  background: rgba(120, 53, 15, 0.28);
  color: #fde68a;
}

.asset-mgr-btn:hover {
  border-color: #f59e0b;
  background: rgba(245, 158, 11, 0.24);
  color: #fff;
}

.mode-switch-btn {
  border-color: rgba(99, 102, 241, 0.38);
  background: rgba(30, 41, 72, 0.65);
  color: #e0e7ff;
  max-width: 210px;
}

.mode-pill-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #34d399;
  box-shadow: 0 0 6px #34d399;
  flex-shrink: 0;
}

.mode-btn-text {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.workspace {
  flex: 1;
  display: flex;
  min-height: 0;
  position: relative;
}

.canvas-pane {
  flex: 1;
  position: relative;
  min-width: 0;
  overflow: hidden;
}

.canvas-ambient-glow {
  position: absolute;
  width: 620px;
  height: 620px;
  top: -220px;
  left: 15%;
  background: radial-gradient(circle, rgba(99, 102, 241, 0.11) 0%, transparent 68%);
  pointer-events: none;
  z-index: 0;
}

.canvas-top-tools {
  position: absolute;
  top: 14px;
  left: 14px;
  z-index: 25;
  display: flex;
  align-items: center;
  gap: 8px;
}

.canvas-hud {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 6px 12px;
  border-radius: 999px;
  background: rgba(11, 16, 29, 0.85);
  backdrop-filter: blur(12px);
  border: 1px solid rgba(148, 163, 184, 0.16);
  font-size: 11.5px;
  color: #cbd5e1;
}

.hud-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #34d399;
}

.hud-dot.running {
  background: #38bdf8;
  box-shadow: 0 0 8px #38bdf8;
}

.hud-sep {
  color: #475569;
}

.palette-trigger-btn {
  height: 29px;
  padding: 0 11px;
  border-radius: 999px;
  border: 1px solid rgba(99, 102, 241, 0.42);
  background: rgba(30, 27, 75, 0.65);
  backdrop-filter: blur(12px);
  color: #e0e7ff;
  font-size: 11.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}

.palette-trigger-btn:hover,
.palette-trigger-btn.active {
  background: rgba(99, 102, 241, 0.35);
  border-color: #818cf8;
  color: #fff;
}

.edge-del-pill {
  height: 29px;
  padding: 0 11px;
  border-radius: 999px;
  border: 1px solid rgba(244, 63, 94, 0.45);
  background: rgba(136, 19, 55, 0.55);
  color: #fecdd3;
  font-size: 11.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}

.node-palette-drawer {
  position: absolute;
  top: calc(100% + 8px);
  left: 0;
  width: 350px;
  padding: 12px;
  border-radius: 13px;
  background: rgba(11, 17, 32, 0.97);
  backdrop-filter: blur(20px);
  border: 1px solid rgba(148, 163, 184, 0.22);
  box-shadow: 0 24px 56px rgba(0, 0, 0, 0.72);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.palette-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 700;
  color: #f1f5f9;
}

.palette-hint {
  font-size: 10.5px;
  font-weight: 400;
  color: var(--text-muted);
}

.palette-grid {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.palette-card {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  border-radius: 9px;
  border: 1px solid rgba(148, 163, 184, 0.14);
  background: rgba(15, 23, 42, 0.65);
  text-align: left;
  cursor: pointer;
  transition: all 0.14s ease;
}

.palette-card:hover {
  border-color: rgba(129, 140, 248, 0.5);
  background: rgba(30, 41, 72, 0.75);
}

.p-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  flex-shrink: 0;
}

.p-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.p-title {
  font-size: 12.5px;
  font-weight: 600;
  color: #f1f5f9;
}

.p-desc {
  font-size: 11px;
  color: #94a3b8;
}

.toast {
  position: absolute;
  top: 14px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 90;
  padding: 8px 16px;
  border-radius: 999px;
  font-size: 12.5px;
  font-weight: 500;
  background: rgba(15, 23, 42, 0.95);
  border: 1px solid rgba(148, 163, 184, 0.25);
  color: #f8fafc;
  box-shadow: 0 12px 32px rgba(0, 0, 0, 0.55);
}

.toast.success {
  border-color: rgba(52, 211, 153, 0.45);
  color: #6ee7b7;
}

.toast.error {
  border-color: rgba(244, 63, 94, 0.5);
  color: #fda4af;
}

.modal-mask {
  position: absolute;
  inset: 0;
  z-index: 200;
  background: rgba(4, 7, 16, 0.78);
  backdrop-filter: blur(8px);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 16px;
}

.modal-card {
  width: min(540px, 95%);
  background: #0d1426;
  border: 1px solid rgba(148, 163, 184, 0.22);
  border-radius: 15px;
  box-shadow: 0 28px 70px rgba(0, 0, 0, 0.72);
  overflow: hidden;
}

.modal-head {
  padding: 16px 18px;
  border-bottom: 1px solid var(--border-subtle);
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.modal-head h3 {
  margin: 0;
  font-size: 15px;
  color: #f8fafc;
}

.modal-sub {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--text-secondary);
}

.icon-close {
  border: none;
  background: rgba(148, 163, 184, 0.12);
  color: #cbd5e1;
  width: 28px;
  height: 28px;
  border-radius: 7px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.modal-body {
  padding: 16px 18px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.m-row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}

.m-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.m-field span {
  font-size: 11.5px;
  color: var(--text-secondary);
}

.modal-foot {
  padding: 12px 18px;
  border-top: 1px solid var(--border-subtle);
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

@container (max-width: 1320px) {
  .hide-compact {
    display: none;
  }
  .mode-switch-btn {
    max-width: 155px;
  }
}

@container (max-width: 1160px) {
  .hide-narrow {
    display: none;
  }
  .mode-switch-btn {
    max-width: 125px;
  }
}

@media (max-width: 1320px) {
  .hide-compact {
    display: none;
  }
  .mode-switch-btn {
    max-width: 155px;
  }
}

@media (max-width: 1160px) {
  .hide-narrow {
    display: none;
  }
  .mode-switch-btn {
    max-width: 125px;
  }
}
</style>

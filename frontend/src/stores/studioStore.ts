import { defineStore } from 'pinia'
import { ref, shallowRef, computed } from 'vue'
import type { Edge, Node } from '@vue-flow/core'
import { studioApi } from '../api/studioApi'
import type {
  NodeDataPayload,
  ProjectDetail,
  ProjectSummary,
  StudioAsset,
  WorkflowGraphSchema,
  WorkflowNodeType
} from '../types/studio'

/** Copilot 对话气泡消息结构 */
export interface CopilotMessage {
  role: 'user' | 'assistant'
  text: string
  actions?: string[]
  time: string
}

/**
 * 工作台全局状态中心（Pinia Store）：
 * 统一驱动无限节点画布拓扑、右侧三合一检查器面板、SSE 实时进度流及单镜音画增量编辑。
 */
export const useStudioStore = defineStore('studio', () => {
  const projects = ref<ProjectSummary[]>([])
  const activeProject = ref<ProjectDetail | null>(null)
  const assetLibrary = ref<StudioAsset[]>([])
  const showAssetModal = ref(false)
  const nodes = shallowRef<Node<NodeDataPayload>[]>([])
  const edges = shallowRef<Edge[]>([])
  const selectedNodeId = ref<string>('node_input')
  const selectedEdgeId = ref<string | null>(null)
  const inspectorTab = ref<'inspector' | 'preview' | 'copilot'>('inspector')

  /** 各可插拔节点类型的默认创建元数据（供自由画布「+ 添加节点」使用，全中文命名） */
  const NODE_BLUEPRINTS: Record<
    WorkflowNodeType,
    { label: string; summary: string; defaultConfig: Record<string, unknown> }
  > = {
    TEXT_INPUT: {
      label: '原始文案与画风',
      summary: '输入故事或解说文案并选择画风',
      defaultConfig: { stylePreset: 'anime_cel', aspectRatio: '9:16' }
    },
    CHUNK: {
      label: '智能分段与剧情记忆',
      summary: '无损语义分段并维护跨幕剧情摘要',
      defaultConfig: { maxChunkChars: 260 }
    },
    CHARACTER_BIBLE: {
      label: '角色与旁白选择',
      summary: '从资产管理库切换旁白与参演角色',
      defaultConfig: { lockAppearance: true }
    },
    SCRIPT: {
      label: '多角色剧本改编',
      summary: '改编为旁白解说与角色对白台词',
      defaultConfig: { pacing: 'short_video' }
    },
    STORYBOARD: {
      label: '分镜导演质检',
      summary: '质检分镜节奏并注入角色外貌记忆',
      defaultConfig: { enableCritic: true, maxWordsPerScene: 45 }
    },
    MEDIA_BATCH: {
      label: '分镜生图与配音',
      summary: '并发生成竖屏原画与多角色配音',
      defaultConfig: { speechRate: 1.15 }
    },
    VIDEO_MOTION: {
      label: '动态画面驱动',
      summary: '生成全动态画面或语音口型同步',
      defaultConfig: { motionEngine: 'auto' }
    },
    BGM_MIX: {
      label: '背景配乐',
      summary: '已停用',
      defaultConfig: {}
    },
    COVER_GEN: {
      label: '竖屏封面',
      summary: '已停用',
      defaultConfig: {}
    },
    COMPOSE: {
      label: '竖屏成片合成',
      summary: '合并动态画面、配音与字幕导出成片',
      defaultConfig: { subtitleFontSize: 52, fps: 30, burnSubtitles: true }
    }
  }

  const isRunning = ref(false)
  const activeRunId = ref<string | null>(null)
  const isSaving = ref(false)
  const toastMessage = ref<string>('')
  const toastType = ref<'info' | 'success' | 'error'>('info')
  const copilotMessages = ref<CopilotMessage[]>([
    {
      role: 'assistant',
      text: '你好！我是 AI 导演助手。你可以直接对我说：“把第2镜改成雨夜特写，语气紧张一点”，我会自动修改对应分镜并仅增量重跑受影响分支。',
      time: new Date().toLocaleTimeString()
    }
  ])

  let activeEventSource: EventSource | null = null

  /** 当前在画布上选中的节点对象 */
  const selectedNode = computed(() => {
    return nodes.value.find((n) => n.id === selectedNodeId.value) || null
  })

  /** 累加所有分镜的真实配音时长 + 每镜 200ms 呼吸停顿，与后端 FFmpeg 合成总时长严格一致 */
  const totalDurationSec = computed(() => {
    if (!activeProject.value?.scenes?.length) return 0
    const ms = activeProject.value.scenes.reduce((acc, s) => acc + (s.durationMs || 3000) + 200, 0)
    return +(ms / 1000).toFixed(1)
  })

  /** 顶部轻量提示条 */
  function showToast(msg: string, type: 'info' | 'success' | 'error' = 'info') {
    toastMessage.value = msg
    toastType.value = type
    window.setTimeout(() => {
      if (toastMessage.value === msg) {
        toastMessage.value = ''
      }
    }, 3500)
  }

  /** 将后端返回的 graphJson 反序列化并装载为 Vue Flow 节点与连线 */
  function hydrateGraph(project: ProjectDetail) {
    try {
      const parsed = JSON.parse(project.graphJson) as WorkflowGraphSchema
      nodes.value = parsed.nodes.map((n) => ({
        id: n.id,
        type: 'studio',
        position: n.position,
        data: {
          ...n.data,
          nodeType: n.type
        }
      }))
      edges.value = parsed.edges.map((e) => ({
        id: e.id,
        source: e.source,
        sourceHandle: e.sourceHandle,
        target: e.target,
        targetHandle: e.targetHandle,
        animated: isRunning.value
      }))
    } catch {
      nodes.value = []
      edges.value = []
    }
  }

  /** 将当前 Vue Flow 画布节点坐标与配置序列化为后端契约 JSON */
  function serializeGraph(): string {
    const schema: WorkflowGraphSchema = {
      schemaVersion: '2.1',
      viewport: { x: 36, y: 80, zoom: 0.8 },
      nodes: nodes.value.map((n) => ({
        id: n.id,
        type: (n.data?.nodeType || 'TEXT_INPUT') as WorkflowNodeType,
        position: { x: Math.round(n.position.x), y: Math.round(n.position.y) },
        data: {
          label: n.data?.label || n.id,
          config: n.data?.config || {},
          status: n.data?.status || 'IDLE',
          inputHash: n.data?.inputHash || '',
          outputRef: n.data?.outputRef || {},
          summary: n.data?.summary || ''
        }
      })),
      edges: edges.value.map((e) => ({
        id: e.id,
        source: e.source,
        sourceHandle: e.sourceHandle || 'out',
        target: e.target,
        targetHandle: e.targetHandle || 'in'
      }))
    }
    return JSON.stringify(schema)
  }

  /** 加载全局角色与旁白资产库 */
  async function loadAssets() {
    assetLibrary.value = await studioApi.listAssets()
  }

  /** 新增或修改全局资产库中的旁白/角色，并刷新当前项目视图 */
  async function saveLibraryAsset(asset: StudioAsset) {
    assetLibrary.value = await studioApi.saveAsset(asset)
    if (activeProject.value) {
      await selectProject(activeProject.value.id)
    }
  }

  /** 删除全局资产库中的指定资产 */
  async function deleteLibraryAsset(assetKey: string) {
    assetLibrary.value = await studioApi.deleteAsset(assetKey)
  }

  /** 上传角色指定视角参考图（正面 / 左侧 / 右侧） */
  async function uploadLibraryAvatar(
    assetKey: string,
    file: File,
    view: 'front' | 'left' | 'right' = 'front'
  ) {
    assetLibrary.value = await studioApi.uploadAssetAvatar(assetKey, file, view)
    if (activeProject.value) {
      await selectProject(activeProject.value.id)
    }
  }

  /** AI 生成角色三视图（正 / 左 / 右） */
  async function generateLibraryCharacterViews(
    assetKey: string,
    view: 'all' | 'front' | 'left' | 'right' = 'all'
  ) {
    assetLibrary.value = await studioApi.generateAssetViews(assetKey, view)
    if (activeProject.value) {
      await selectProject(activeProject.value.id)
    }
  }

  /** 合成并试听角色或旁白配音 */
  async function previewLibraryVoice(payload: {
    assetKey?: string
    assetType: string
    name: string
    voiceId: string
    speechRate: number
    sampleText?: string
  }) {
    const res = await studioApi.previewAssetAudio(payload)
    if (res.assets?.length) {
      assetLibrary.value = res.assets
    }
    return res
  }

  /** 上传角色或旁白参考配音音频 */
  async function uploadLibraryAudio(assetKey: string, file: File) {
    assetLibrary.value = await studioApi.uploadAssetAudio(assetKey, file)
  }

  /** 在当前项目中切换默认旁白与勾选参演角色 */
  async function bindProjectAssets(narratorAssetKey: string, characterAssetKeys: string[]) {
    if (!activeProject.value) return
    const updated = await studioApi.updateProjectAssets(activeProject.value.id, {
      narratorAssetKey,
      characterAssetKeys
    })
    activeProject.value = updated
    hydrateGraph(updated)
    showToast('已更新当前项目的旁白与参演角色', 'success')
  }

  /** 加载项目列表并默认选中第一个项目 */
  async function loadProjects() {
    projects.value = await studioApi.listProjects()
    if (!activeProject.value && projects.value.length > 0) {
      await selectProject(projects.value[0].id)
    }
  }

  /** 切换当前激活项目并刷新画布 */
  async function selectProject(projectId: string) {
    const detail = await studioApi.getProjectDetail(projectId)
    activeProject.value = detail
    hydrateGraph(detail)
    if (!nodes.value.some((n) => n.id === selectedNodeId.value)) {
      selectedNodeId.value = nodes.value[0]?.id || 'node_input'
    }
  }

  /** 新建漫剧/科普项目 */
  async function createProject(payload: {
    title: string
    category: string
    stylePreset: string
    aspectRatio: string
    sourceText: string
  }) {
    const id = await studioApi.createProject(payload)
    await loadProjects()
    await selectProject(id)
    showToast('新漫剧项目已创建', 'success')
  }

  /** 删除指定项目并自动切换至剩余首个项目 */
  async function deleteProject(projectId: string) {
    await studioApi.deleteProject(projectId)
    projects.value = projects.value.filter((p) => p.id !== projectId)
    if (activeProject.value?.id === projectId) {
      activeProject.value = null
      if (projects.value.length > 0) {
        await selectProject(projects.value[0].id)
      } else {
        nodes.value = []
        edges.value = []
      }
    }
    showToast('项目已移除', 'info')
  }

  /** 保存当前画布拓扑及全局正文/画风 */
  async function saveCurrentGraph(overrides?: { sourceText?: string; stylePreset?: string; stylePromptEn?: string }) {
    if (!activeProject.value) return
    isSaving.value = true
    try {
      const updated = await studioApi.saveGraph(activeProject.value.id, {
        graphJson: serializeGraph(),
        sourceText: overrides?.sourceText ?? activeProject.value.sourceText,
        stylePreset: overrides?.stylePreset ?? activeProject.value.stylePreset,
        stylePromptEn: overrides?.stylePromptEn ?? activeProject.value.stylePromptEn,
        version: activeProject.value.version
      })
      activeProject.value = updated
      showToast('画布与配置已保存', 'success')
    } catch (e) {
      showToast((e as Error).message, 'error')
    } finally {
      isSaving.value = false
    }
  }

  /** 触发全图或指定下游分支的工作流运行，并挂载 SSE 监听实时进度 */
  async function runWorkflow(fromNodeId?: string, forceRerun = false) {
    if (!activeProject.value || isRunning.value) return
    await saveCurrentGraph()
    isRunning.value = true
    edges.value = edges.value.map((e) => ({ ...e, animated: true }))

    try {
      const run = await studioApi.startRun(activeProject.value.id, fromNodeId, forceRerun)
      activeRunId.value = run.id
      attachSse(run.id)
    } catch (e) {
      isRunning.value = false
      activeRunId.value = null
      edges.value = edges.value.map((edge) => ({ ...edge, animated: false }))
      showToast((e as Error).message, 'error')
    }
  }

  /** 停止并取消当前正在执行的工作流任务 */
  async function cancelCurrentRun() {
    if (!activeRunId.value) return
    try {
      await studioApi.cancelRun(activeRunId.value)
      showToast('正在停止当前运行任务...', 'info')
    } catch (e) {
      showToast((e as Error).message, 'error')
    }
  }

  /** 建立 SSE 订阅并将节点状态与单镜出图结果实时同步至画布和侧边栏 */
  function attachSse(runId: string) {
    if (activeEventSource) {
      activeEventSource.close()
    }
    activeEventSource = studioApi.subscribeRunEvents(runId, {
      onNodeStatus: (evt) => {
        nodes.value = nodes.value.map((n) => {
          if (n.id !== evt.nodeId || !n.data) return n
          return {
            ...n,
            data: {
              ...n.data,
              status: evt.status as NodeDataPayload['status'],
              cached: evt.cached,
              summary: evt.summary,
              outputRef: evt.outputRef ? { ...n.data.outputRef, ...evt.outputRef } : n.data.outputRef
            }
          }
        })
      },
      onSceneReady: (evt) => {
        if (!activeProject.value) return
        const s = activeProject.value.scenes.find((item) => item.id === evt.sceneId)
        if (s) {
          s.imageUrl = evt.imageUrl
          s.audioUrl = evt.audioUrl
          s.durationMs = evt.durationMs
          s.status = 'READY'
          s.errorMessage = undefined
        }
      },
      onDone: async (evt) => {
        isRunning.value = false
        activeRunId.value = null
        edges.value = edges.value.map((e) => ({ ...e, animated: false }))
        if (activeProject.value) {
          await selectProject(activeProject.value.id)
        }
        showToast('工作流执行完成', 'success')
        inspectorTab.value = 'preview'
      },
      onError: async (err) => {
        isRunning.value = false
        activeRunId.value = null
        edges.value = edges.value.map((e) => ({ ...e, animated: false }))
        if (activeProject.value) {
          await selectProject(activeProject.value.id)
        }
        if (err.status === 'CANCELED') {
          showToast('工作流已取消运行', 'info')
        } else {
          showToast(`执行失败: ${err.message}`, 'error')
        }
      }
    })
  }

  /** 保存角色记忆卡修改 */
  async function updateCharacter(
    charId: string,
    payload: {
      name: string
      aliases: string[]
      appearanceEn: string
      voiceId: string
      speechRate: number
      stateNotes?: string
    }
  ) {
    if (!activeProject.value) return
    const updated = await studioApi.updateCharacter(activeProject.value.id, charId, payload)
    const idx = activeProject.value.characters.findIndex((c) => c.id === charId)
    if (idx >= 0) {
      activeProject.value.characters[idx] = updated
    }
    showToast(`角色「${updated.name}」记忆已更新，可从分镜节点增量重跑`, 'success')
  }

  /** 保存单镜脚本与视觉参数修改 */
  async function updateScene(
    sceneId: string,
    payload: {
      speakerKey: string
      characterKeys?: string[]
      narration: string
      emotion: string
      visualPromptEn: string
      cameraMotion: string
    }
  ) {
    if (!activeProject.value) return
    const updated = await studioApi.updateScene(sceneId, payload)
    const idx = activeProject.value.scenes.findIndex((s) => s.id === sceneId)
    if (idx >= 0) {
      activeProject.value.scenes[idx] = updated
    }
    showToast(`第 ${updated.seq} 镜已保存`, 'success')
  }

  /** 单镜 AI 重绘图片 */
  async function regenSceneImage(sceneId: string) {
    if (!activeProject.value) return
    const updated = await studioApi.regenerateSceneImage(sceneId)
    const idx = activeProject.value.scenes.findIndex((s) => s.id === sceneId)
    if (idx >= 0) {
      activeProject.value.scenes[idx] = updated
    }
    showToast(`第 ${updated.seq} 镜画面已重绘`, 'success')
  }

  /** 单镜上传本地图片替换 */
  async function uploadSceneImage(sceneId: string, file: File) {
    if (!activeProject.value) return
    const updated = await studioApi.uploadSceneImage(sceneId, file)
    const idx = activeProject.value.scenes.findIndex((s) => s.id === sceneId)
    if (idx >= 0) {
      activeProject.value.scenes[idx] = updated
    }
    showToast(`第 ${updated.seq} 镜自定义图片已替换`, 'success')
  }

  /** 单镜重配 TTS 语音 */
  async function regenSceneTts(sceneId: string) {
    if (!activeProject.value) return
    const updated = await studioApi.regenerateSceneTts(sceneId)
    const idx = activeProject.value.scenes.findIndex((s) => s.id === sceneId)
    if (idx >= 0) {
      activeProject.value.scenes[idx] = updated
    }
    showToast(`第 ${updated.seq} 镜配音已更新 (${(updated.durationMs / 1000).toFixed(1)}s)`, 'success')
  }

  /** 发送自然语言指令至右侧画布 Copilot */
  async function sendCopilot(instruction: string) {
    if (!activeProject.value || !instruction.trim()) return
    copilotMessages.value.push({
      role: 'user',
      text: instruction.trim(),
      time: new Date().toLocaleTimeString()
    })
    try {
      const res = await studioApi.sendCopilot(activeProject.value.id, instruction.trim(), true)
      copilotMessages.value.push({
        role: 'assistant',
        text: res.reply,
        actions: res.executedActions,
        time: new Date().toLocaleTimeString()
      })
      if (res.triggeredRunId) {
        isRunning.value = true
        activeRunId.value = res.triggeredRunId
        edges.value = edges.value.map((e) => ({ ...e, animated: true }))
        attachSse(res.triggeredRunId)
      } else {
        await selectProject(activeProject.value.id)
      }
    } catch (e) {
      copilotMessages.value.push({
        role: 'assistant',
        text: '执行失败：' + (e as Error).message,
        time: new Date().toLocaleTimeString()
      })
    }
  }

  /** 在自由画布上新增一个指定类型的节点 */
  function addNodeToCanvas(nodeType: WorkflowNodeType, pos?: { x: number; y: number }) {
    const bp = NODE_BLUEPRINTS[nodeType]
    const suffix = Math.floor(Date.now() % 100000)
    const id = `node_${nodeType.toLowerCase()}_${suffix}`
    const maxX = nodes.value.reduce((m, n) => Math.max(m, n.position.x), 300)
    const position = pos || { x: Math.min(2050, maxX + 120), y: 260 + (nodes.value.length % 3) * 90 }

    const created: Node<NodeDataPayload> = {
      id,
      type: 'studio',
      position,
      data: {
        label: bp.label,
        config: { ...bp.defaultConfig },
        status: 'IDLE',
        inputHash: '',
        outputRef: {},
        summary: bp.summary,
        nodeType
      }
    }
    nodes.value = [...nodes.value, created]
    selectedNodeId.value = id
    inspectorTab.value = 'inspector'
    showToast(`已添加节点「${bp.label}」，请拖拽右侧圆点连线后保存`, 'info')
  }

  /** 在画布两个节点之间建立有向连线（自动拦截环路自连、重复连线与首尾非法连线） */
  function connectNodes(source: string, target: string, sourceHandle = 'out', targetHandle = 'in') {
    if (!source || !target || source === target) return
    const srcNode = nodes.value.find((n) => n.id === source)
    const tgtNode = nodes.value.find((n) => n.id === target)
    if (!srcNode || !tgtNode) return
    const srcType = srcNode.data?.nodeType
    const tgtType = tgtNode.data?.nodeType
    if (srcType === 'COMPOSE' || srcType === 'COVER_GEN' || tgtType === 'TEXT_INPUT') {
      showToast('输出终点节点不能作为上游，原始输入节点不能作为下游', 'error')
      return
    }
    if (edges.value.some((e) => e.source === source && e.target === target)) {
      return
    }
    const newEdge: Edge = {
      id: `e_${source}_${target}_${Date.now() % 10000}`,
      source,
      sourceHandle,
      target,
      targetHandle,
      animated: isRunning.value
    }
    edges.value = [...edges.value, newEdge]
  }

  /** 从画布上删除指定节点及其关联连线 */
  function removeNodeFromCanvas(nodeId: string) {
    const target = nodes.value.find((n) => n.id === nodeId)
    if (!target) return
    if (target.data?.nodeType === 'TEXT_INPUT' && nodes.value.filter((n) => n.data?.nodeType === 'TEXT_INPUT').length <= 1) {
      showToast('至少需要保留一个原始文本输入起点节点', 'info')
      return
    }
    nodes.value = nodes.value.filter((n) => n.id !== nodeId)
    edges.value = edges.value.filter((e) => e.source !== nodeId && e.target !== nodeId)
    if (selectedNodeId.value === nodeId) {
      selectedNodeId.value = nodes.value[0]?.id || ''
    }
    showToast(`已移除节点「${target.data?.label || nodeId}」`, 'info')
  }

  /** 删除画布上选中的单条连线 */
  function removeEdgeFromCanvas(edgeId: string) {
    edges.value = edges.value.filter((e) => e.id !== edgeId)
    if (selectedEdgeId.value === edgeId) {
      selectedEdgeId.value = null
    }
    showToast('连线已断开', 'info')
  }

  /** 一键将旧版 7 节点项目平滑升级为 10 节点全功能拓扑（保留全部已有分镜、图片、视频与配音资产） */
  async function upgradeToFullTenNodeGraph() {
    if (!activeProject.value) return
    const mediaNode = nodes.value.find((n) => n.data?.nodeType === 'MEDIA_BATCH')
    const composeNode = nodes.value.find((n) => n.data?.nodeType === 'COMPOSE')
    if (!mediaNode || !composeNode) {
      showToast('当前画布为自定义拓扑，可直接从组件库按需添加节点', 'info')
      return
    }

    const baseX = mediaNode.position.x + 330
    const nextNodes = [...nodes.value]
    const nextEdges = edges.value.filter((e) => !(e.source === mediaNode.id && e.target === composeNode.id))

    const ensureNode = (id: string, type: WorkflowNodeType, x: number, y: number) => {
      let existing = nextNodes.find((n) => n.data?.nodeType === type)
      if (!existing) {
        const bp = NODE_BLUEPRINTS[type]
        existing = {
          id,
          type: 'studio',
          position: { x, y },
          data: {
            label: bp.label,
            config: { ...bp.defaultConfig },
            status: 'IDLE',
            inputHash: '',
            outputRef: {},
            summary: bp.summary,
            nodeType: type
          }
        }
        nextNodes.push(existing)
      }
      return existing
    }

    const motionNode = ensureNode('node_motion', 'VIDEO_MOTION', baseX, 55)
    const bgmNode = ensureNode('node_bgm', 'BGM_MIX', baseX, 225)
    const coverNode = ensureNode('node_cover', 'COVER_GEN', baseX, 405)

    // 将成片合成节点右移留出清晰布局空间，并更新首帧生图节点标题
    mediaNode.data = { ...mediaNode.data!, label: '首帧生图 + TTS 对齐' }
    composeNode.position = { x: Math.max(composeNode.position.x, baseX + 340), y: 140 }

    const addEdgeSafe = (src: string, tgt: string) => {
      if (!nextEdges.some((e) => e.source === src && e.target === tgt)) {
        nextEdges.push({ id: `e_${src}_${tgt}`, source: src, sourceHandle: 'out', target: tgt, targetHandle: 'in' })
      }
    }
    addEdgeSafe(mediaNode.id, motionNode.id)
    addEdgeSafe(mediaNode.id, bgmNode.id)
    addEdgeSafe(mediaNode.id, coverNode.id)
    addEdgeSafe(motionNode.id, composeNode.id)
    addEdgeSafe(bgmNode.id, composeNode.id)

    nodes.value = nextNodes
    edges.value = nextEdges
    await saveCurrentGraph()
    showToast('已升级为 10 节点精修工作流（动态视频 + BGM 闪避混音 + 爆款封面）', 'success')
  }

  return {
    projects,
    activeProject,
    assetLibrary,
    showAssetModal,
    nodes,
    edges,
    selectedNodeId,
    selectedEdgeId,
    selectedNode,
    inspectorTab,
    isRunning,
    activeRunId,
    isSaving,
    toastMessage,
    toastType,
    copilotMessages,
    totalDurationSec,
    showToast,
    loadAssets,
    saveLibraryAsset,
    deleteLibraryAsset,
    uploadLibraryAvatar,
    generateLibraryCharacterViews,
    previewLibraryVoice,
    uploadLibraryAudio,
    bindProjectAssets,
    loadProjects,
    selectProject,
    createProject,
    deleteProject,
    saveCurrentGraph,
    runWorkflow,
    cancelCurrentRun,
    addNodeToCanvas,
    connectNodes,
    removeNodeFromCanvas,
    removeEdgeFromCanvas,
    upgradeToFullTenNodeGraph,
    updateCharacter,
    updateScene,
    regenSceneImage,
    uploadSceneImage,
    regenSceneTts,
    sendCopilot
  }
})

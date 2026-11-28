import type {
  AiModeProfile,
  AiModeStoreState,
  BaseResponse,
  CharacterBible,
  CopilotResponse,
  ProjectDetail,
  ProjectSummary,
  SceneAsset,
  StudioAsset,
  VoicePreviewResponse,
  WorkflowRun
} from '../types/studio'

/**
 * 统一封装的 HTTP 请求工具：自动识别 JSON 请求与 FormData 文件上传，并统一解包 BaseResponse。
 */
async function request<T>(url: string, options?: RequestInit): Promise<T> {
  const isFormData = options?.body instanceof FormData
  const headers: HeadersInit = isFormData
    ? { ...(options?.headers || {}) }
    : { 'Content-Type': 'application/json', ...(options?.headers || {}) }

  const res = await fetch(url, {
    ...options,
    headers
  })
  const json = (await res.json()) as BaseResponse<T>
  if (!res.ok || json.code !== 0) {
    throw new Error(json.message || `HTTP ${res.status}`)
  }
  return json.data
}

/**
 * ClipFlow Studio 前后端交互 API 客户端集合
 */
export const studioApi = {
  /** 获取全局旁白与角色资产库列表 */
  listAssets(): Promise<StudioAsset[]> {
    return request('/api/assets')
  },

  /** 新增或更新全局旁白/角色资产 */
  saveAsset(asset: StudioAsset): Promise<StudioAsset[]> {
    return request('/api/assets', {
      method: 'PUT',
      body: JSON.stringify(asset)
    })
  },

  /** 删除全局资产库中的指定资产 */
  deleteAsset(assetKey: string): Promise<StudioAsset[]> {
    return request(`/api/assets/${encodeURIComponent(assetKey)}`, { method: 'DELETE' })
  },

  /** 上传角色指定视角参考图（front 正面 / left 左侧 / right 右侧） */
  uploadAssetAvatar(
    assetKey: string,
    file: File,
    view: 'front' | 'left' | 'right' = 'front'
  ): Promise<StudioAsset[]> {
    const formData = new FormData()
    formData.append('file', file)
    return request(
      `/api/assets/${encodeURIComponent(assetKey)}/avatar?view=${encodeURIComponent(view)}`,
      {
        method: 'POST',
        body: formData
      }
    )
  },

  /** AI 生成角色三视图（view=all 全套正/左/右三视图，或单视角重绘） */
  generateAssetViews(
    assetKey: string,
    view: 'all' | 'front' | 'left' | 'right' = 'all'
  ): Promise<StudioAsset[]> {
    return request(
      `/api/assets/${encodeURIComponent(assetKey)}/generate-views?view=${encodeURIComponent(view)}`,
      { method: 'POST' }
    )
  },

  /** 生成角色或旁白配音试听语音 */
  previewAssetAudio(payload: {
    assetKey?: string
    assetType: string
    name: string
    voiceId: string
    speechRate: number
    sampleText?: string
  }): Promise<VoicePreviewResponse> {
    return request('/api/assets/preview-audio', {
      method: 'POST',
      body: JSON.stringify(payload)
    })
  },

  /** 上传角色或旁白自定义参考音频 */
  uploadAssetAudio(assetKey: string, file: File): Promise<StudioAsset[]> {
    const formData = new FormData()
    formData.append('file', file)
    return request(`/api/assets/${encodeURIComponent(assetKey)}/audio`, {
      method: 'POST',
      body: formData
    })
  },

  /** 在项目中切换选用的默认旁白资产与参演角色资产列表 */
  updateProjectAssets(
    projectId: string,
    payload: { narratorAssetKey: string; characterAssetKeys: string[] }
  ): Promise<ProjectDetail> {
    return request(`/api/projects/${projectId}/assets`, {
      method: 'PUT',
      body: JSON.stringify(payload)
    })
  },

  /** 获取全部项目摘要列表 */
  listProjects(): Promise<ProjectSummary[]> {
    return request('/api/projects')
  },

  /** 获取全部出片方式与各方式独立模型配置 */
  getModes(): Promise<AiModeStoreState> {
    return request('/api/admin/modes')
  },

  /** 切换当前全局生效的出片方式 */
  activateMode(modeId: string): Promise<AiModeStoreState> {
    return request(`/api/admin/modes/${encodeURIComponent(modeId)}/activate`, { method: 'POST' })
  },

  /** 保存或新增一套出片方式模型档案 */
  saveModeProfile(profile: AiModeProfile, activate = false): Promise<AiModeStoreState> {
    return request(`/api/admin/modes?activate=${activate}`, {
      method: 'PUT',
      body: JSON.stringify(profile)
    })
  },

  /** 删除指定自定义出片方式 */
  deleteModeProfile(modeId: string): Promise<AiModeStoreState> {
    return request(`/api/admin/modes/${encodeURIComponent(modeId)}`, { method: 'DELETE' })
  },

  /** 创建新漫剧/科普项目并初始化默认 7 节点画布 */
  createProject(payload: {
    title: string
    category: string
    stylePreset: string
    aspectRatio: string
    sourceText: string
  }): Promise<string> {
    return request('/api/projects', {
      method: 'POST',
      body: JSON.stringify(payload)
    })
  },

  /** 获取单个项目全量详情（画布 + 角色记忆卡 + 分片 + 分镜） */
  getProjectDetail(projectId: string): Promise<ProjectDetail> {
    return request(`/api/projects/${projectId}`)
  },

  /** 删除指定工作流项目 */
  deleteProject(projectId: string): Promise<void> {
    return request(`/api/projects/${projectId}`, { method: 'DELETE' })
  },

  /** 保存前端 Vue Flow 画布布局与全局正文/画风配置（带乐观锁版本号） */
  saveGraph(
    projectId: string,
    payload: {
      graphJson: string
      sourceText?: string
      stylePreset?: string
      stylePromptEn?: string
      version?: number
    }
  ): Promise<ProjectDetail> {
    return request(`/api/projects/${projectId}/graph`, {
      method: 'PUT',
      body: JSON.stringify(payload)
    })
  },

  /** 更新 L2 角色记忆卡设定 */
  updateCharacter(
    projectId: string,
    charId: string,
    payload: {
      name: string
      aliases: string[]
      appearanceEn: string
      voiceId: string
      speechRate: number
      stateNotes?: string
    }
  ): Promise<CharacterBible> {
    return request(`/api/projects/${projectId}/characters/${charId}`, {
      method: 'PUT',
      body: JSON.stringify(payload)
    })
  },

  /** 修改单条分镜参数（说话人、出场角色列表、台词、情绪、画面提示词、运镜） */
  updateScene(
    sceneId: string,
    payload: {
      speakerKey: string
      characterKeys?: string[]
      narration: string
      emotion: string
      visualPromptEn: string
      cameraMotion: string
    }
  ): Promise<SceneAsset> {
    return request(`/api/scenes/${sceneId}`, {
      method: 'PUT',
      body: JSON.stringify(payload)
    })
  },

  /** 单镜 AI 重绘画面 */
  regenerateSceneImage(sceneId: string): Promise<SceneAsset> {
    return request(`/api/scenes/${sceneId}/regenerate-image`, { method: 'POST' })
  },

  /** 上传本地自定义图片（PNG/JPG/WEBP）替换单镜画面 */
  uploadSceneImage(sceneId: string, file: File): Promise<SceneAsset> {
    const formData = new FormData()
    formData.append('file', file)
    return request(`/api/scenes/${sceneId}/upload-image`, {
      method: 'POST',
      body: formData
    })
  },

  /** 单镜重新合成 TTS 音频并自动对齐时长 */
  regenerateSceneTts(sceneId: string): Promise<SceneAsset> {
    return request(`/api/scenes/${sceneId}/regenerate-tts`, { method: 'POST' })
  },

  /** 触发全图执行或从指定节点向下游增量重跑 */
  startRun(projectId: string, fromNodeId?: string, forceRerun = false): Promise<WorkflowRun> {
    return request(`/api/projects/${projectId}/runs`, {
      method: 'POST',
      body: JSON.stringify({ fromNodeId: fromNodeId || null, forceRerun })
    })
  },

  /** 中途停止并取消正在运行的工作流任务 */
  cancelRun(runId: string): Promise<WorkflowRun> {
    return request(`/api/runs/${runId}/cancel`, { method: 'POST' })
  },

  /** 向右侧画布 Copilot 发送自然语言修改指令 */
  sendCopilot(projectId: string, instruction: string, autoRerun = true): Promise<CopilotResponse> {
    return request(`/api/projects/${projectId}/copilot`, {
      method: 'POST',
      body: JSON.stringify({ instruction, autoRerun })
    })
  },

  /** 订阅指定运行批次的 SSE 实时事件流 */
  subscribeRunEvents(
    runId: string,
    handlers: {
      onNodeStatus: (data: {
        nodeId: string
        status: string
        cached: boolean
        summary: string
        outputRef?: Record<string, unknown>
      }) => void
      onSceneReady: (data: { sceneId: string; imageUrl: string; audioUrl: string; durationMs: number }) => void
      onDone: (data: { status: string; tokenUsage: number; videoUrl: string }) => void
      onError: (data: { status?: string; message: string }) => void
    }
  ): EventSource {
    const es = new EventSource(`/api/runs/${runId}/events`)
    es.addEventListener('node_status', (e) => {
      handlers.onNodeStatus(JSON.parse((e as MessageEvent).data))
    })
    es.addEventListener('scene_ready', (e) => {
      handlers.onSceneReady(JSON.parse((e as MessageEvent).data))
    })
    es.addEventListener('workflow_done', (e) => {
      handlers.onDone(JSON.parse((e as MessageEvent).data))
      es.close()
    })
    es.addEventListener('workflow_error', (e) => {
      const data = JSON.parse((e as MessageEvent).data)
      handlers.onError({ status: data.status, message: data.message || '执行失败' })
      es.close()
    })
    es.onerror = () => {
      es.close()
    }
    return es
  }
}

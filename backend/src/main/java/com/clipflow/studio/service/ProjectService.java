package com.clipflow.studio.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.clipflow.studio.model.dto.CharacterUpdateRequest;
import com.clipflow.studio.model.dto.GraphSaveRequest;
import com.clipflow.studio.model.dto.ProjectAssetBindingRequest;
import com.clipflow.studio.model.dto.ProjectCreateRequest;
import com.clipflow.studio.model.dto.SceneUpdateRequest;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.vo.StudioVOs;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 项目、画布、角色记忆卡与单镜资产业务服务接口。
 */
public interface ProjectService extends IService<Project> {

    /** 创建新项目并初始化默认 7 节点画布 */
    Long createProject(ProjectCreateRequest request);

    /** 逻辑删除指定项目及其关联分片、角色与分镜数据 */
    void deleteProject(Long projectId);

    /** 查询项目摘要列表 */
    List<StudioVOs.ProjectSummaryVO> listProjects();

    /** 查询项目完整详情（自动合并节点最新运行态到画布 JSON） */
    StudioVOs.ProjectDetailVO getProjectDetail(Long projectId);

    /** 保存画布静态拓扑与全局参数（乐观锁校验） */
    StudioVOs.ProjectDetailVO saveGraph(Long projectId, GraphSaveRequest request);

    /** 从全局资产库为项目切换默认旁白与启用角色 */
    StudioVOs.ProjectDetailVO updateProjectAssets(Long projectId, ProjectAssetBindingRequest request);

    /** 更新 L2 角色记忆卡 */
    StudioVOs.CharacterVO updateCharacter(Long projectId, Long characterId, CharacterUpdateRequest request);

    /** 编辑单条分镜参数 */
    StudioVOs.SceneVO updateScene(Long sceneId, SceneUpdateRequest request);

    /** 单镜 AI 重绘图片（远程 I/O 置于数据库事务外） */
    StudioVOs.SceneVO regenerateSceneImage(Long sceneId);

    /** 上传本地自定义图片替换单镜画面 */
    StudioVOs.SceneVO uploadSceneImage(Long sceneId, MultipartFile file);

    /** 单镜重新合成 TTS 音频并回填真实时长（远程 I/O 置于数据库事务外） */
    StudioVOs.SceneVO regenerateSceneTts(Long sceneId);
}

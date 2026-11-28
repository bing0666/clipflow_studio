package com.clipflow.studio.controller;

import com.clipflow.studio.common.BaseResponse;
import com.clipflow.studio.model.dto.SceneUpdateRequest;
import com.clipflow.studio.model.vo.StudioVOs;
import com.clipflow.studio.service.ProjectService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 单镜细粒度编辑与媒体重生成控制器：支持改台词/出场角色、单镜 AI 重绘、上传本地自定义图替换与重配 TTS。
 */
@Tag(name = "Scenes", description = "单镜脚本编辑、图片上传替换与单镜音画重生成接口")
@Validated
@RestController
@RequestMapping("/api/scenes")
@RequiredArgsConstructor
public class SceneController {

    private final ProjectService projectService;

    /**
     * 修改单镜台词、说话人、出场角色列表、画面提示词、情绪或运镜方式。
     */
    @Operation(summary = "编辑单条分镜参数")
    @PutMapping("/{sceneId}")
    public BaseResponse<StudioVOs.SceneVO> updateScene(
            @PathVariable @Positive Long sceneId,
            @Valid @RequestBody SceneUpdateRequest request
    ) {
        return BaseResponse.ok(projectService.updateScene(sceneId, request));
    }

    /**
     * 单独调用生图模型重绘某一张分镜图，并更新该镜生图缓存指纹。
     */
    @Operation(summary = "单镜 AI 重绘画面")
    @PostMapping("/{sceneId}/regenerate-image")
    public BaseResponse<StudioVOs.SceneVO> regenerateImage(@PathVariable @Positive Long sceneId) {
        return BaseResponse.ok(projectService.regenerateSceneImage(sceneId));
    }

    /**
     * 上传本地自定义图片（PNG/JPG/WEBP）替换单镜画面，并写入 manual: 保护指纹防止增量重跑时被 AI 覆盖。
     */
    @Operation(summary = "上传自定义图片替换单镜画面")
    @PostMapping(value = "/{sceneId}/upload-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public BaseResponse<StudioVOs.SceneVO> uploadImage(
            @PathVariable @Positive Long sceneId,
            @RequestParam("file") MultipartFile file
    ) {
        return BaseResponse.ok(projectService.uploadSceneImage(sceneId, file));
    }

    /**
     * 单独重新合成某镜 TTS 音频，探测真实毫秒时长回填 durationMs 并更新 TTS 缓存指纹。
     */
    @Operation(summary = "单镜重新合成 TTS 配音并对齐时长")
    @PostMapping("/{sceneId}/regenerate-tts")
    public BaseResponse<StudioVOs.SceneVO> regenerateTts(@PathVariable @Positive Long sceneId) {
        return BaseResponse.ok(projectService.regenerateSceneTts(sceneId));
    }
}

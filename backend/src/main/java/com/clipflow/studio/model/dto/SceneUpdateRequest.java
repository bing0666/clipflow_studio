package com.clipflow.studio.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 单镜脚本与画面参数更新请求 DTO。
 *
 * @param speakerKey     配音说话人 charKey
 * @param characterKeys  本镜画面出场锁脸角色 charKey 列表
 * @param narration      口播或对话台词
 * @param emotion        情绪标签
 * @param visualPromptEn 英文画面提示词
 * @param cameraMotion   运镜预设
 */
public record SceneUpdateRequest(
        String speakerKey,
        List<String> characterKeys,
        @NotBlank @Size(max = 120, message = "单镜台词不能超过120字") String narration,
        String emotion,
        @NotBlank String visualPromptEn,
        String cameraMotion
) {}

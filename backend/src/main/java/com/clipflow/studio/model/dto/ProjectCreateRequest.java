package com.clipflow.studio.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 新建短视频工作流项目请求 DTO。
 *
 * @param title       项目标题
 * @param category    赛道分类（COMIC_DRAMA / NOVEL_PROMO / SCIENCE）
 * @param stylePreset 全局画风预设
 * @param aspectRatio 画幅比例（如 9:16）
 * @param sourceText  原始小说或科普正文
 */
public record ProjectCreateRequest(
        @NotBlank @Size(max = 128) String title,
        String category,
        String stylePreset,
        String aspectRatio,
        @NotBlank String sourceText
) {}

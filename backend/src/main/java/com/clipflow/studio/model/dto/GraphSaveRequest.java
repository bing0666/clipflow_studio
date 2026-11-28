package com.clipflow.studio.model.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 保存前端 Vue Flow 画布拓扑及全局配置请求 DTO。
 *
 * @param graphJson     序列化后的画布 JSON
 * @param sourceText    可选更新的原始长文本
 * @param stylePreset   可选更新的全局画风预设
 * @param stylePromptEn 可选自定义的全局画风英文后缀
 * @param version       乐观锁版本号
 */
public record GraphSaveRequest(
        @NotBlank String graphJson,
        String sourceText,
        String stylePreset,
        String stylePromptEn,
        Integer version
) {}

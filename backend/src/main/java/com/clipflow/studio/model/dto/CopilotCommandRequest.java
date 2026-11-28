package com.clipflow.studio.model.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 画布自然语言 Copilot 导演指令请求 DTO。
 *
 * @param instruction 用户的自然语言修改指令（如“把第2镜改成雨夜特写，语气紧张一点”）
 * @param autoRerun   修改完分镜后是否自动触发受影响下游节点的增量重跑
 */
public record CopilotCommandRequest(
        @NotBlank String instruction,
        Boolean autoRerun
) {}

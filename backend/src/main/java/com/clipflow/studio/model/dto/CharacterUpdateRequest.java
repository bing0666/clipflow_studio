package com.clipflow.studio.model.dto;

import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;
import java.util.List;

/**
 * 更新 L2 角色记忆卡请求 DTO。
 *
 * @param name         角色展示名称
 * @param aliases      角色别名列表
 * @param appearanceEn 锁定的英文外貌 Prompt
 * @param voiceId      绑定的 TTS 音色 ID
 * @param speechRate   语速倍率
 * @param stateNotes   角色动态状态备注
 */
public record CharacterUpdateRequest(
        @NotBlank String name,
        List<String> aliases,
        String appearanceEn,
        @NotBlank String voiceId,
        BigDecimal speechRate,
        String stateNotes
) {}

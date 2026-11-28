package com.clipflow.studio.model.dto;

import java.util.List;

/**
 * 项目绑定切换旁白资产与参演角色资产请求 DTO。
 *
 * @param narratorAssetKey   选中的默认旁白资产 Key（如 narrator_yunxi）
 * @param characterAssetKeys 勾选启用的参演角色资产 Key 列表（纯旁白视频可传空数组）
 */
public record ProjectAssetBindingRequest(
        String narratorAssetKey,
        List<String> characterAssetKeys
) {}

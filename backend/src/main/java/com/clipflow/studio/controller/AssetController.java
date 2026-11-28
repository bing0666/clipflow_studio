package com.clipflow.studio.controller;

import com.clipflow.studio.common.BaseResponse;
import com.clipflow.studio.config.AssetLibraryService;
import com.clipflow.studio.config.AssetLibraryService.StudioAsset;
import com.clipflow.studio.config.AssetLibraryService.VoicePreviewRequest;
import com.clipflow.studio.config.AssetLibraryService.VoicePreviewResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 全局角色与旁白资产管理控制器：
 * 支持角色三视图（正面、左侧、右侧）上传与 AI 生成，以及角色/旁白配音试听与参考音频上传。
 */
@RestController
@RequestMapping("/api/assets")
@RequiredArgsConstructor
public class AssetController {

    private final AssetLibraryService assetLibraryService;

    /** 获取全部旁白与角色资产列表 */
    @GetMapping
    public BaseResponse<List<StudioAsset>> listAssets() {
        return BaseResponse.ok(assetLibraryService.listAll());
    }

    /** 新增或更新单个旁白/角色资产 */
    @PutMapping
    public BaseResponse<List<StudioAsset>> saveAsset(@RequestBody StudioAsset asset) {
        return BaseResponse.ok(assetLibraryService.upsertAsset(asset));
    }

    /** 删除指定资产 */
    @DeleteMapping("/{assetKey}")
    public BaseResponse<List<StudioAsset>> deleteAsset(@PathVariable String assetKey) {
        return BaseResponse.ok(assetLibraryService.deleteAsset(assetKey));
    }

    /** 上传角色指定视角参考图（front 正面 / left 左侧 / right 右侧） */
    @PostMapping("/{assetKey}/avatar")
    public BaseResponse<List<StudioAsset>> uploadAvatar(
            @PathVariable String assetKey,
            @RequestParam(value = "view", defaultValue = "front") String view,
            @RequestParam("file") MultipartFile file
    ) {
        return BaseResponse.ok(assetLibraryService.uploadViewImage(assetKey, view, file));
    }

    /** AI 生成角色三视图（view=all 一次生成正/左/右全套三视图，或 front/left/right 单视角重绘） */
    @PostMapping("/{assetKey}/generate-views")
    public BaseResponse<List<StudioAsset>> generateCharacterViews(
            @PathVariable String assetKey,
            @RequestParam(value = "view", defaultValue = "all") String view
    ) {
        return BaseResponse.ok(assetLibraryService.generateCharacterViews(assetKey, view));
    }

    /** 合成并试听角色或旁白配音音色 */
    @PostMapping("/preview-audio")
    public BaseResponse<VoicePreviewResponse> previewVoiceAudio(@RequestBody VoicePreviewRequest request) {
        return BaseResponse.ok(assetLibraryService.previewVoiceAudio(request));
    }

    /** 上传角色或旁白的自定义参考音频 */
    @PostMapping("/{assetKey}/audio")
    public BaseResponse<List<StudioAsset>> uploadSampleAudio(
            @PathVariable String assetKey,
            @RequestParam("file") MultipartFile file
    ) {
        return BaseResponse.ok(assetLibraryService.uploadSampleAudio(assetKey, file));
    }
}

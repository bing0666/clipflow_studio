package com.clipflow.studio.controller;

import com.clipflow.studio.common.BaseResponse;
import com.clipflow.studio.config.AiRuntimeConfigService;
import com.clipflow.studio.config.AiRuntimeConfigService.ModeProfile;
import com.clipflow.studio.config.AiRuntimeConfigService.ModeStoreState;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 出片方式与多模型通道后台管理控制器：
 * 支持查看全部方式档案（密钥自动脱敏）、一键切换生效方式、独立编辑保存每种方式的四维模型参数以及新增自定义方式。
 */
@RestController
@RequestMapping("/api/admin/modes")
@RequiredArgsConstructor
public class AdminConfigController {

    private final AiRuntimeConfigService runtimeConfigService;

    /** 查询全部出片方式及当前激活方式（API Key 自动掩码脱敏） */
    @GetMapping
    public BaseResponse<ModeStoreState> getModes() {
        return BaseResponse.ok(maskState(runtimeConfigService.getState()));
    }

    /** 一键切换当前生效的出片方式 */
    @PostMapping("/{modeId}/activate")
    public BaseResponse<ModeStoreState> activate(@PathVariable String modeId) {
        return BaseResponse.ok(maskState(runtimeConfigService.activateMode(modeId)));
    }

    /** 保存或新增一套出片方式档案 */
    @PutMapping
    public BaseResponse<ModeStoreState> saveProfile(
            @RequestBody ModeProfile profile,
            @RequestParam(defaultValue = "false") boolean activate
    ) {
        return BaseResponse.ok(maskState(runtimeConfigService.upsertProfile(profile, activate)));
    }

    /** 删除一套自定义出片方式 */
    @DeleteMapping("/{modeId}")
    public BaseResponse<ModeStoreState> deleteProfile(@PathVariable String modeId) {
        return BaseResponse.ok(maskState(runtimeConfigService.deleteProfile(modeId)));
    }

    private ModeStoreState maskState(ModeStoreState raw) {
        List<ModeProfile> masked = raw.profiles().stream().map(this::maskProfile).toList();
        return new ModeStoreState(raw.activeModeId(), masked);
    }

    private ModeProfile maskProfile(ModeProfile p) {
        return new ModeProfile(
                p.modeId(),
                p.modeName(),
                p.description(),
                p.llmProvider(),
                p.llmBaseUrl(),
                maskSecret(p.llmApiKey()),
                p.llmModel(),
                p.imageProvider(),
                p.imageBaseUrl(),
                maskSecret(p.imageApiKey()),
                p.imageModel(),
                p.videoMode(),
                p.videoProvider(),
                p.videoBaseUrl(),
                maskSecret(p.videoApiKey()),
                p.videoModel(),
                p.videoResolution(),
                p.videoDurationSec(),
                p.ttsProvider(),
                p.ttsBaseUrl(),
                maskSecret(p.ttsApiKey()),
                p.defaultVoice()
        );
    }

    private String maskSecret(String secret) {
        if (!StringUtils.hasText(secret)) {
            return "";
        }
        String s = secret.trim();
        if (s.length() <= 8) {
            return "****";
        }
        return s.substring(0, 6) + "****" + s.substring(s.length() - 4);
    }
}

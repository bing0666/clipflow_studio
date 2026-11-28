package com.clipflow.studio.config;

import com.clipflow.studio.ai.LocalAssetStorage;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 多出片方式与模型通道运行时配置中心：
 * 每一种工作流方式（如「阿里百炼全动态 I2V」、「本机免 Key 口型动态漫」、「智谱免费图生视频」）各自独立保存一套
 * LLM、生图、图生视频、TTS 模型参数，支持前端后台管理界面热切换与持久化保存。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiRuntimeConfigService {

    private final AiProperties bootProps;
    private final LocalAssetStorage storage;
    private final ObjectMapper objectMapper;

    private volatile ModeStoreState currentState;

    /** 单套出片方式的完整四维模型配置档案 */
    public record ModeProfile(
            String modeId,
            String modeName,
            String description,
            String llmProvider,
            String llmBaseUrl,
            String llmApiKey,
            String llmModel,
            String imageProvider,
            String imageBaseUrl,
            String imageApiKey,
            String imageModel,
            String videoMode,
            String videoProvider,
            String videoBaseUrl,
            String videoApiKey,
            String videoModel,
            String videoResolution,
            int videoDurationSec,
            String ttsProvider,
            String ttsBaseUrl,
            String ttsApiKey,
            String defaultVoice
    ) {}

    /** 持久化存储结构（当前激活方式 ID + 全部方式列表） */
    public record ModeStoreState(
            String activeModeId,
            List<ModeProfile> profiles
    ) {}

    @PostConstruct
    public void init() {
        if ("mock".equalsIgnoreCase(bootProps.llm().provider())) {
            this.currentState = buildInitialState();
            return;
        }
        Path file = resolveConfigFile();
        if (Files.isRegularFile(file)) {
            try {
                String json = Files.readString(file, StandardCharsets.UTF_8);
                ModeStoreState loaded = objectMapper.readValue(json, ModeStoreState.class);
                if (loaded != null && loaded.profiles() != null && !loaded.profiles().isEmpty()) {
                    this.currentState = loaded;
                    log.info("已加载多方式模型配置文件，当前生效方式: {}", loaded.activeModeId());
                    return;
                }
            } catch (Exception ex) {
                log.warn("读取历史模型方式配置失败，重建默认配置: {}", ex.getMessage());
            }
        }
        this.currentState = buildInitialState();
        persistState(this.currentState);
    }

    /** 获取完整后台配置状态 */
    public ModeStoreState getState() {
        return currentState;
    }

    /** 获取当前正在生效的出片方式配置档案 */
    public ModeProfile getActiveProfile() {
        ModeStoreState state = this.currentState;
        if (state == null || state.profiles() == null || state.profiles().isEmpty()) {
            state = buildInitialState();
            this.currentState = state;
        }
        for (ModeProfile p : state.profiles()) {
            if (Objects.equals(p.modeId(), state.activeModeId())) {
                return p;
            }
        }
        return state.profiles().getFirst();
    }

    /** 切换当前激活的出片方式 */
    public synchronized ModeStoreState activateMode(String modeId) {
        ModeStoreState state = getState();
        boolean exists = state.profiles().stream().anyMatch(p -> Objects.equals(p.modeId(), modeId));
        if (!exists) {
            throw new IllegalArgumentException("未找到指定的出片方式: " + modeId);
        }
        ModeStoreState updated = new ModeStoreState(modeId, state.profiles());
        this.currentState = updated;
        persistState(updated);
        log.info("已切换工作流生效方式为: {}", modeId);
        return updated;
    }

    /** 新增或更新某一套出片方式档案（可选同步设为当前生效方式） */
    public synchronized ModeStoreState upsertProfile(ModeProfile incoming, boolean setActive) {
        ModeStoreState state = getState();
        Map<String, ModeProfile> map = new LinkedHashMap<>();
        for (ModeProfile existing : state.profiles()) {
            map.put(existing.modeId(), existing);
        }
        ModeProfile old = map.get(incoming.modeId());
        ModeProfile merged = preserveMaskedKeys(old, incoming);
        map.put(merged.modeId(), merged);

        String nextActive = setActive ? merged.modeId() : state.activeModeId();
        ModeStoreState updated = new ModeStoreState(nextActive, new ArrayList<>(map.values()));
        this.currentState = updated;
        persistState(updated);
        return updated;
    }

    /** 删除自定义方式（至少保留一套激活方式） */
    public synchronized ModeStoreState deleteProfile(String modeId) {
        ModeStoreState state = getState();
        if (state.profiles().size() <= 1) {
            throw new IllegalArgumentException("至少需要保留一套出片方式");
        }
        List<ModeProfile> remaining = state.profiles().stream()
                .filter(p -> !Objects.equals(p.modeId(), modeId))
                .toList();
        String nextActive = Objects.equals(state.activeModeId(), modeId)
                ? remaining.getFirst().modeId()
                : state.activeModeId();
        ModeStoreState updated = new ModeStoreState(nextActive, remaining);
        this.currentState = updated;
        persistState(updated);
        return updated;
    }

    private ModeProfile preserveMaskedKeys(ModeProfile old, ModeProfile next) {
        if (old == null) {
            return next;
        }
        return new ModeProfile(
                next.modeId(),
                next.modeName(),
                next.description(),
                next.llmProvider(),
                next.llmBaseUrl(),
                unmaskOrKeep(old.llmApiKey(), next.llmApiKey()),
                next.llmModel(),
                next.imageProvider(),
                next.imageBaseUrl(),
                unmaskOrKeep(old.imageApiKey(), next.imageApiKey()),
                next.imageModel(),
                next.videoMode(),
                next.videoProvider(),
                next.videoBaseUrl(),
                unmaskOrKeep(old.videoApiKey(), next.videoApiKey()),
                next.videoModel(),
                StringUtils.hasText(next.videoResolution()) ? next.videoResolution() : "720P",
                next.videoDurationSec() > 0 ? next.videoDurationSec() : 5,
                next.ttsProvider(),
                next.ttsBaseUrl(),
                unmaskOrKeep(old.ttsApiKey(), next.ttsApiKey()),
                StringUtils.hasText(next.defaultVoice()) ? next.defaultVoice() : "zh-CN-YunxiNeural"
        );
    }

    private String unmaskOrKeep(String oldVal, String newVal) {
        if (newVal != null && newVal.contains("****")) {
            return oldVal;
        }
        return newVal == null ? "" : newVal.trim();
    }

    private ModeStoreState buildInitialState() {
        String envBailianUrl = System.getenv().getOrDefault(
                "BAILIAN_LLM_BASE_URL",
                "https://llm-2dpd0bisn9bhbizl.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"
        );
        String envBailianKey = System.getenv().getOrDefault("BAILIAN_API_KEY", "");

        // 方式一：阿里百炼全动态图生视频方案（LLM 用 qwen3.5-plus，生图用 z-image-turbo，视频用 wan2.6-i2v-flash）
        ModeProfile bailianMode = new ModeProfile(
                "bailian_i2v",
                "方式一：阿里百炼 · 全动态图生视频",
                "百炼 Qwen3.5 编剧 + 百炼高速生图 + 通义万相 Wan2.6 图生视频（手势、眼神、发丝、雨夜全动态）+ Edge-TTS 配音",
                "openai",
                envBailianUrl,
                envBailianKey,
                "qwen3.5-plus",
                "bailian",
                "https://dashscope.aliyuncs.com",
                envBailianKey,
                "z-image-turbo",
                "cloud_i2v",
                "bailian",
                "https://dashscope.aliyuncs.com",
                envBailianKey,
                "wan2.6-i2v-flash",
                "720P",
                5,
                "edge",
                "",
                "",
                "zh-CN-YunxiNeural"
        );

        // 方式二：本机 Antigravity 免 Key 2D 双帧口型动态漫方案
        ModeProfile localMode = new ModeProfile(
                "local_antigravity",
                "方式二：本机免 Key · 双帧口型动态漫",
                "本机 Antigravity LLM + 本机 9:16 国漫原画与开口差分帧对口型 + Edge-TTS 真人配音（零 API 费用）",
                bootProps.llm().provider(),
                bootProps.llm().baseUrl(),
                bootProps.llm().apiKey(),
                bootProps.llm().model(),
                bootProps.image().provider(),
                bootProps.image().baseUrl(),
                bootProps.image().apiKey(),
                bootProps.image().model(),
                "local_lipsync",
                "local",
                "",
                "",
                "local-kuchipaku",
                "1080P",
                5,
                bootProps.tts().provider(),
                bootProps.tts().baseUrl(),
                bootProps.tts().apiKey(),
                bootProps.tts().defaultVoice()
        );

        // 方式三：智谱清影 CogVideoX-Flash 免费图生视频预设
        ModeProfile zhipuMode = new ModeProfile(
                "zhipu_free_i2v",
                "方式三：智谱清影 · 免费图生视频预设",
                "本机 Antigravity 锁脸首帧 + 智谱免费 CogVideoX-Flash 图生视频 + Edge-TTS 配音（填智谱 Key 即可零成本跑动态视频）",
                "antigravity",
                "https://open.bigmodel.cn/api/paas/v4",
                "",
                "glm-4-flash",
                "antigravity",
                "",
                "",
                "image-generator",
                "cloud_i2v",
                "zhipu",
                "https://open.bigmodel.cn/api/paas/v4",
                "",
                "cogvideox-flash",
                "720P",
                5,
                "edge",
                "",
                "",
                "zh-CN-YunxiNeural"
        );

        String defaultActive = StringUtils.hasText(envBailianKey) ? "bailian_i2v" : "local_antigravity";
        return new ModeStoreState(defaultActive, List.of(bailianMode, localMode, zhipuMode));
    }

    private Path resolveConfigFile() {
        return storage.resolvePath("config/ai-mode-profiles.json");
    }

    private void persistState(ModeStoreState state) {
        // 单元测试内存模式下若不希望污染外部目录也仅写于本地 data/assets/config 下
        try {
            Path file = resolveConfigFile();
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(state);
            Files.writeString(file, json, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            log.warn("持久化保存模型方式配置失败: {}", ex.getMessage());
        }
    }
}

package com.clipflow.studio.ai;

import com.clipflow.studio.config.AiProperties;
import com.clipflow.studio.config.AiRuntimeConfigService;
import com.clipflow.studio.config.AiRuntimeConfigService.ModeProfile;
import com.clipflow.studio.config.FfmpegProperties;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.manager.LipSyncHelper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * 可插拔多模态 AI 统一网关：
 * 1. LLM 通道：支持 antigravity（本机免 Key）、openai（DeepSeek 等）、mock；
 * 2. 文生图通道：支持 antigravity（本机 agy 内置 image-generator 直出真实 9:16 漫剧插画）、openai（Flux 等）、mock；
 * 3. TTS 通道：支持 edge（微软免费真人神经网络中文多角色语音 Edge-TTS）、openai、mock；
 * 4. 内置独立 Semaphore 并发限流与 ffprobe 真实音频毫秒时长探测。
 */
@Slf4j
@Service
public class AiGateway {

    private static final List<String> COMMON_FFPROBE_PATHS = List.of(
            "/opt/homebrew/bin/ffprobe",
            "/usr/local/bin/ffprobe"
    );

    private final AiProperties aiProperties;
    private final FfmpegProperties ffmpegProperties;
    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;
    private final LocalAssetStorage storage;
    private final AntigravityLocalClient antigravityLocalClient;
    private final EdgeTtsClient edgeTtsClient;
    private final AiRuntimeConfigService runtimeConfigService;
    private final CloudVideoAndImageClient cloudVideoClient;
    /** 生图并发信号量限流器 */
    private final Semaphore imageSemaphore;
    /** 图生视频并发信号量限流器 */
    private final Semaphore videoSemaphore;
    /** TTS 并发信号量限流器 */
    private final Semaphore ttsSemaphore;

    public AiGateway(
            AiProperties aiProperties,
            FfmpegProperties ffmpegProperties,
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            LocalAssetStorage storage,
            AntigravityLocalClient antigravityLocalClient,
            EdgeTtsClient edgeTtsClient,
            AiRuntimeConfigService runtimeConfigService,
            CloudVideoAndImageClient cloudVideoClient
    ) {
        this.aiProperties = aiProperties;
        this.ffmpegProperties = ffmpegProperties;
        this.restClientBuilder = restClientBuilder;
        this.objectMapper = objectMapper;
        this.storage = storage;
        this.antigravityLocalClient = antigravityLocalClient;
        this.edgeTtsClient = edgeTtsClient;
        this.runtimeConfigService = runtimeConfigService;
        this.cloudVideoClient = cloudVideoClient;
        this.imageSemaphore = new Semaphore(Math.max(1, aiProperties.image().maxConcurrency()));
        this.videoSemaphore = new Semaphore(2);
        this.ttsSemaphore = new Semaphore(Math.max(1, aiProperties.tts().maxConcurrency()));
    }

    /** LLM 调用返回结果 */
    public record LlmCallResult(String content, int estimatedTokens) {}
    /** 生图调用返回结果 */
    public record ImageGenResult(String imageUrl, long seed) {}
    /** TTS 调用返回结果 */
    public record TtsGenResult(String audioUrl, int durationMs) {}

    /** 判断当前生效方式是否启用了云端 AI 图生视频（I2V）全动态模式 */
    public boolean isCloudI2vMode() {
        return "cloud_i2v".equalsIgnoreCase(runtimeConfigService.getActiveProfile().videoMode());
    }

    /** 获取当前生效的方式 ID，用于节点缓存指纹隔离 */
    public String activeModeSignature() {
        ModeProfile p = runtimeConfigService.getActiveProfile();
        return p.modeId() + ":" + p.imageProvider() + ":" + p.videoMode() + ":" + p.videoProvider() + ":" + p.videoModel();
    }

    /**
     * 判断当前是否处于零成本本地 Mock 大模型模式。
     */
    public boolean isMockLlm() {
        ModeProfile active = runtimeConfigService.getActiveProfile();
        String provider = active.llmProvider();
        if ("antigravity".equalsIgnoreCase(provider)) {
            return false;
        }
        return "mock".equalsIgnoreCase(provider)
                || !StringUtils.hasText(active.llmApiKey());
    }

    /**
     * 调用大模型生成 JSON 对象：根据当前激活方式动态路由至本机 Antigravity 或远端兼容接口（如阿里百炼 Qwen / DeepSeek）。
     */
    public LlmCallResult chatJson(String systemPrompt, String userPrompt, String modelOverride) {
        ModeProfile active = runtimeConfigService.getActiveProfile();
        if ("antigravity".equalsIgnoreCase(active.llmProvider())) {
            return antigravityLocalClient.chatJson(systemPrompt, userPrompt);
        }
        String model = StringUtils.hasText(modelOverride) ? modelOverride : active.llmModel();
        if (isMockLlm()) {
            throw new IllegalStateException("Mock 模式下应走本地确定性生成器分支");
        }
        try {
            RestClient client = restClientBuilder.baseUrl(active.llmBaseUrl()).build();
            java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("model", model);
            body.put("temperature", 0.4);
            if (isBailianOrQwen(active.llmBaseUrl(), model)) {
                body.put("enable_thinking", false);
            }
            body.put("response_format", Map.of("type", "json_object"));
            body.put("messages", List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", userPrompt)
            ));
            String raw = client.post()
                    .uri("/chat/completions")
                    .header("Authorization", "Bearer " + active.llmApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(raw);
            String content = root.path("choices").path(0).path("message").path("content").asText();
            int totalTokens = root.path("usage").path("total_tokens").asInt(
                    estimateTokens(systemPrompt) + estimateTokens(userPrompt) + estimateTokens(content)
            );
            return new LlmCallResult(content, totalTokens);
        } catch (Exception e) {
            log.error("调用上游 LLM 接口失败 (model={}): {}", model, e.getMessage(), e);
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                    "LLM 调用失败 (model=" + model + "): " + e.getMessage());
        }
    }

    private boolean isBailianOrQwen(String baseUrl, String model) {
        String u = baseUrl == null ? "" : baseUrl.toLowerCase();
        String m = model == null ? "" : model.toLowerCase();
        return u.contains("aliyuncs.com") || m.contains("qwen");
    }

    /**
     * 生成单镜 9:16 竖屏分镜图：
     * - provider=antigravity：调用本机 agy 内置 image-generator 生成真实高清漫剧插画；
     * - provider=openai：调用 SiliconFlow Flux / OpenAI Images 兼容接口；
     * - provider=mock：使用 Java2D 生成本地占位分镜帧。
     */
    public ImageGenResult generateImage(Long projectId, Long sceneId, String fullPrompt, int sceneSeq, String caption) {
        try {
            imageSemaphore.acquire();
            long seed = ThreadLocalRandom.current().nextLong(100000, 99999999);
            ModeProfile active = runtimeConfigService.getActiveProfile();
            String imgProvider = active.imageProvider();

            // 1. 通过本机官方 Antigravity 内置生图子智能体生成真实漫剧插画（免 API Key）
            if ("antigravity".equalsIgnoreCase(imgProvider)) {
                AntigravityLocalClient.GeneratedImagePayload generated = antigravityLocalClient.generateImage(fullPrompt);
                String relPath = "projects/" + projectId + "/images/scene_" + sceneId + "_" + seed + generated.extension();
                String url = storage.saveBytes(relPath, generated.bytes());
                return new ImageGenResult(url, seed);
            }

            // 2. 阿里云百炼高速文生图通道（如 z-image-turbo / wan2.7-image）
            String pngRelPath = "projects/" + projectId + "/images/scene_" + sceneId + "_" + seed + ".png";
            if ("bailian".equalsIgnoreCase(imgProvider) && StringUtils.hasText(active.imageApiKey())) {
                byte[] imgBytes = cloudVideoClient.generateBailianImage(
                        active.imageBaseUrl(), active.imageApiKey(), active.imageModel(), fullPrompt
                );
                String url = storage.saveBytes(pngRelPath, imgBytes);
                return new ImageGenResult(url, seed);
            }

            // 3. 远端 OpenAI / SiliconFlow 兼容生图 API
            if (!"mock".equalsIgnoreCase(imgProvider) && StringUtils.hasText(active.imageApiKey())) {
                byte[] imgBytes = callOpenAiCompatibleImage(active.imageBaseUrl(), active.imageApiKey(), active.imageModel(), fullPrompt, seed);
                String url = storage.saveBytes(pngRelPath, imgBytes);
                return new ImageGenResult(url, seed);
            }

            // 3. 本地零成本 Java2D 占位图兜底
            byte[] png = renderStylizedMockFrame(sceneSeq, fullPrompt, caption, seed);
            String url = storage.saveBytes(pngRelPath, png);
            return new ImageGenResult(url, seed);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "生图任务被中断");
        } finally {
            imageSemaphore.release();
        }
    }

    /**
     * 当处于「AI 图生视频全动态方式（cloud_i2v）」时，将单镜首帧图转化为真正人物动作、眼神、发丝与环境全动态的 MP4 视频片段。
     */
    public String generateMotionVideoClip(String baseImageUrl, String visualPrompt, String narration, boolean isDialogue) {
        if (!StringUtils.hasText(baseImageUrl)) {
            return null;
        }
        Path firstFrame = storage.resolveFromPublicUrl(baseImageUrl);
        String clipRelPath = LipSyncHelper.deriveMotionClipRelPath(baseImageUrl);
        if (firstFrame == null || !Files.isRegularFile(firstFrame) || !StringUtils.hasText(clipRelPath)) {
            return null;
        }
        ModeProfile active = runtimeConfigService.getActiveProfile();
        String motionSuffix = isDialogue
                ? "，人物说话神态自然，眼神灵动，发丝与衣角微动，流畅动态画面"
                : "，镜头光影与环境细节自然流动，动作流畅生动";
        String fullMotionPrompt = (visualPrompt == null ? "" : visualPrompt.trim()) + motionSuffix;

        try {
            videoSemaphore.acquire();
            byte[] mp4Bytes = cloudVideoClient.generateImageToVideo(
                    active.videoProvider(),
                    active.videoBaseUrl(),
                    active.videoApiKey(),
                    active.videoModel(),
                    active.videoResolution(),
                    active.videoDurationSec(),
                    firstFrame,
                    fullMotionPrompt
            );
            if (mp4Bytes == null || mp4Bytes.length == 0) {
                return null;
            }
            return storage.saveBytes(clipRelPath, mp4Bytes);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "图生视频任务被中断");
        } finally {
            videoSemaphore.release();
        }
    }

    /**
     * 为角色对白镜头生成与闭口原画像素对齐的「开口说话差分帧」，并通过局部羽化蒙版锁定原图背景消除闪烁：
     * - provider=antigravity：调用本机 agy image-generator 对闭口原画做局部开口编辑 + Java2D 羽化锁背景融合；
     * - 其余模式：生成本地开口帧供离线开发与单测验证。
     *
     * @param baseImageUrl      已保存的闭口原画公开 URL
     * @param speakerName       说话角色中文名
     * @param speakerAppearance 说话角色英文外貌描述
     * @return 生成并融合保存后的伴生开口帧公开 URL
     */
    public String generateTalkingImage(String baseImageUrl, String speakerName, String speakerAppearance) {
        if (!StringUtils.hasText(baseImageUrl)) {
            return null;
        }
        Path closedPath = storage.resolveFromPublicUrl(baseImageUrl);
        String talkRelPath = LipSyncHelper.deriveTalkImageRelPath(baseImageUrl);
        if (closedPath == null || !Files.isRegularFile(closedPath) || !StringUtils.hasText(talkRelPath)) {
            return null;
        }

        try {
            imageSemaphore.acquire();
            BufferedImage closedImg = ImageIO.read(closedPath.toFile());
            if (closedImg == null) {
                return null;
            }

            String imgProvider = runtimeConfigService.getActiveProfile().imageProvider();
            if ("antigravity".equalsIgnoreCase(imgProvider) || "bailian".equalsIgnoreCase(imgProvider)) {
                AntigravityLocalClient.GeneratedImagePayload rawTalk = antigravityLocalClient.generateTalkingFrame(
                        closedPath, speakerName, speakerAppearance
                );
                BufferedImage rawOpenImg = ImageIO.read(new ByteArrayInputStream(rawTalk.bytes()));
                byte[] stabilizedPng = LipSyncHelper.stabilizeTalkingFrameToPng(closedImg, rawOpenImg);
                if (stabilizedPng != null) {
                    return storage.saveBytes(talkRelPath, stabilizedPng);
                }
                // 若极端情况下整图发生构图偏移，回退保存原图副本以保持画面绝对稳定且避免重复无效重试
                try (ByteArrayOutputStream fallbackOut = new ByteArrayOutputStream()) {
                    ImageIO.write(closedImg, "png", fallbackOut);
                    return storage.saveBytes(talkRelPath, fallbackOut.toByteArray());
                }
            }

            byte[] mockTalkPng = LipSyncHelper.renderMockTalkingFrameToPng(closedImg);
            return storage.saveBytes(talkRelPath, mockTalkPng);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "角色开口帧生成被中断");
        } catch (Exception ex) {
            log.warn("角色开口帧编辑降级跳过（保留静态原画运镜）: {}", ex.getMessage());
            return null;
        } finally {
            imageSemaphore.release();
        }
    }

    /**
     * 合成单镜角色配音音频，并通过 ffprobe 探测真实毫秒时长以驱动“以音定画”：
     * - provider=edge / edge-tts：调用免费真人中文神经网络配音 Edge-TTS；
     * - provider=openai：调用 OpenAI Speech 兼容接口；
     * - provider=mock：生成本地测试 WAV 音频。
     */
    public TtsGenResult generateTts(Long projectId, Long sceneId, String text, String voiceId, double speechRate) {
        try {
            ttsSemaphore.acquire();
            long nonce = System.currentTimeMillis() % 100000;
            ModeProfile active = runtimeConfigService.getActiveProfile();
            String ttsProvider = active.ttsProvider();

            // 1. 免费真人神经网络中文多角色语音（Edge-TTS）
            if ("edge".equalsIgnoreCase(ttsProvider) || "edge-tts".equalsIgnoreCase(ttsProvider)) {
                String mp3RelPath = "projects/" + projectId + "/audio/scene_" + sceneId + "_" + nonce + ".mp3";
                Path savedPath = storage.resolvePath(mp3RelPath);
                edgeTtsClient.synthesizeToMp3(text, voiceId, speechRate, savedPath);
                int realMs = probeAudioDurationMs(savedPath, estimateNarrationMs(text, speechRate));
                log.info("Edge-TTS 配音完成: sceneId={}, voice={}, duration={}ms", sceneId, voiceId, realMs);
                return new TtsGenResult(storage.toPublicUrl(mp3RelPath), realMs);
            }

            // 2. OpenAI 兼容 Speech API
            if ("openai".equalsIgnoreCase(ttsProvider)
                    && StringUtils.hasText(active.ttsApiKey())
                    && StringUtils.hasText(active.ttsBaseUrl())) {
                String mp3RelPath = "projects/" + projectId + "/audio/scene_" + sceneId + "_" + nonce + ".mp3";
                byte[] audioBytes = callOpenAiCompatibleTts(active.ttsBaseUrl(), active.ttsApiKey(), text, voiceId, speechRate);
                String url = storage.saveBytes(mp3RelPath, audioBytes);
                Path savedPath = storage.resolvePath(mp3RelPath);
                int realMs = probeAudioDurationMs(savedPath, estimateNarrationMs(text, speechRate));
                return new TtsGenResult(url, realMs);
            }

            // 3. 本地 WAV 测试音兜底
            String wavRelPath = "projects/" + projectId + "/audio/scene_" + sceneId + "_" + nonce + ".wav";
            int durationMs = estimateNarrationMs(text, speechRate);
            byte[] wav = synthesizeVoiceLikeWav(durationMs, voiceId);
            String url = storage.saveBytes(wavRelPath, wav);
            return new TtsGenResult(url, durationMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "TTS 配音任务被中断");
        } finally {
            ttsSemaphore.release();
        }
    }

    /**
     * 为全局资产管理库生成角色立绘或三视图原始图片字节数组。
     *
     * @param prompt    中文角色视图描述提示词
     * @param wideSheet true 表示生成 16:9 横版三视图设定图，false 表示生成竖版单视角立绘
     */
    public byte[] generateRawImageBytes(String prompt, boolean wideSheet) {
        try {
            imageSemaphore.acquire();
            long seed = ThreadLocalRandom.current().nextLong(100000, 99999999);
            ModeProfile active = runtimeConfigService.getActiveProfile();
            String imgProvider = active.imageProvider();

            if ("antigravity".equalsIgnoreCase(imgProvider)) {
                return antigravityLocalClient.generateImage(prompt).bytes();
            }
            if ("bailian".equalsIgnoreCase(imgProvider) && StringUtils.hasText(active.imageApiKey())) {
                return cloudVideoClient.generateBailianImage(
                        active.imageBaseUrl(),
                        active.imageApiKey(),
                        active.imageModel(),
                        prompt,
                        wideSheet ? "1280*720" : "720*1280"
                );
            }
            if (!"mock".equalsIgnoreCase(imgProvider) && StringUtils.hasText(active.imageApiKey())) {
                return callOpenAiCompatibleImage(active.imageBaseUrl(), active.imageApiKey(), active.imageModel(), prompt, seed);
            }
            return renderStylizedMockFrame(1, prompt, "角色设定图", seed);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "角色立绘生成任务被中断");
        } finally {
            imageSemaphore.release();
        }
    }

    /**
     * 为全局资产管理库合成角色或旁白的试听语音（优先走免费 Edge-TTS，不依赖云端视频/生图余额）。
     */
    public TtsGenResult generateAssetVoicePreview(String fileTag, String sampleText, String voiceId, double speechRate) {
        try {
            ttsSemaphore.acquire();
            String cleanTag = (fileTag == null ? "sample" : fileTag.replaceAll("[^a-zA-Z0-9_-]", "_"));
            long nonce = System.currentTimeMillis() % 1000000;
            String text = StringUtils.hasText(sampleText) ? sampleText.trim() : "大家好，这是一段角色与旁白音色试听。";
            ModeProfile active = runtimeConfigService.getActiveProfile();
            String ttsProvider = active.ttsProvider();

            if ("edge".equalsIgnoreCase(ttsProvider) || "edge-tts".equalsIgnoreCase(ttsProvider) || !StringUtils.hasText(ttsProvider)) {
                String mp3RelPath = "library/audio/" + cleanTag + "_" + nonce + ".mp3";
                Path savedPath = storage.resolvePath(mp3RelPath);
                if (savedPath.getParent() != null) {
                    try {
                        Files.createDirectories(savedPath.getParent());
                    } catch (IOException ignored) {
                    }
                }
                edgeTtsClient.synthesizeToMp3(text, voiceId, speechRate, savedPath);
                int realMs = probeAudioDurationMs(savedPath, estimateNarrationMs(text, speechRate));
                return new TtsGenResult(storage.toPublicUrl(mp3RelPath), realMs);
            }

            if ("openai".equalsIgnoreCase(ttsProvider)
                    && StringUtils.hasText(active.ttsApiKey())
                    && StringUtils.hasText(active.ttsBaseUrl())) {
                String mp3RelPath = "library/audio/" + cleanTag + "_" + nonce + ".mp3";
                byte[] audioBytes = callOpenAiCompatibleTts(active.ttsBaseUrl(), active.ttsApiKey(), text, voiceId, speechRate);
                String url = storage.saveBytes(mp3RelPath, audioBytes);
                Path savedPath = storage.resolvePath(mp3RelPath);
                int realMs = probeAudioDurationMs(savedPath, estimateNarrationMs(text, speechRate));
                return new TtsGenResult(url, realMs);
            }

            String wavRelPath = "library/audio/" + cleanTag + "_" + nonce + ".wav";
            int durationMs = estimateNarrationMs(text, speechRate);
            byte[] wav = synthesizeVoiceLikeWav(durationMs, voiceId);
            String url = storage.saveBytes(wavRelPath, wav);
            return new TtsGenResult(url, durationMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "试听语音生成被中断");
        } finally {
            ttsSemaphore.release();
        }
    }

    /**
     * 轻量估算中英文混合文本的 Token 数（用于上下文预算裁剪）。
     */
    public int estimateTokens(String text) {
        if (!StringUtils.hasText(text)) {
            return 0;
        }
        return Math.max(1, (int) Math.ceil(text.length() * 0.7));
    }

    /**
     * 调用本机 ffprobe 读取真实音频文件的精确时长（毫秒），自动兼容 Homebrew 安装目录。
     */
    private int probeAudioDurationMs(Path audioFile, int fallbackMs) {
        if (audioFile == null) {
            return fallbackMs;
        }
        String ffprobeCmd = resolveFfprobeBinary();
        try {
            Process p = new ProcessBuilder(
                    ffprobeCmd,
                    "-v", "error",
                    "-show_entries", "format=duration",
                    "-of", "default=noprint_wrappers=1:nokey=1",
                    audioFile.toAbsolutePath().toString()
            ).start();
            String out;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                out = reader.readLine();
            }
            if (p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0 && StringUtils.hasText(out)) {
                double seconds = Double.parseDouble(out.trim());
                if (seconds > 0.2) {
                    return (int) Math.round(seconds * 1000.0);
                }
            }
        } catch (Exception e) {
            log.debug("ffprobe 探测音频时长不可用 ({}), 回退使用估算时长 {}ms", e.getMessage(), fallbackMs);
        }
        return fallbackMs;
    }

    private String resolveFfprobeBinary() {
        String configured = ffmpegProperties.ffprobePath();
        if ("ffprobe".equals(configured)) {
            for (String candidate : COMMON_FFPROBE_PATHS) {
                Path p = Path.of(candidate);
                if (Files.isRegularFile(p) && Files.isExecutable(p)) {
                    return p.toAbsolutePath().toString();
                }
            }
        }
        return configured;
    }

    private byte[] callOpenAiCompatibleImage(String baseUrl, String apiKey, String model, String prompt, long seed) {
        try {
            RestClient client = restClientBuilder.baseUrl(baseUrl).build();
            Map<String, Object> body = Map.of(
                    "model", model,
                    "prompt", prompt,
                    "size", "1080x1920",
                    "response_format", "b64_json",
                    "seed", seed
            );
            String raw = client.post()
                    .uri("/images/generations")
                    .header("Authorization", "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(raw);
            String b64 = root.path("data").path(0).path("b64_json").asText();
            if (StringUtils.hasText(b64)) {
                return Base64.getDecoder().decode(b64);
            }
            String imageUrl = root.path("data").path(0).path("url").asText();
            if (StringUtils.hasText(imageUrl)) {
                return restClientBuilder.build().get().uri(imageUrl).retrieve().body(byte[].class);
            }
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "上游生图接口返回内容为空");
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "生图接口异常: " + e.getMessage());
        }
    }

    private byte[] callOpenAiCompatibleTts(String baseUrl, String apiKey, String text, String voiceId, double speechRate) {
        try {
            RestClient client = restClientBuilder.baseUrl(baseUrl).build();
            Map<String, Object> body = Map.of(
                    "model", "tts-1",
                    "input", text,
                    "voice", StringUtils.hasText(voiceId) ? voiceId : "alloy",
                    "speed", speechRate
            );
            return client.post()
                    .uri("/audio/speech")
                    .header("Authorization", "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(byte[].class);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "TTS 接口异常: " + e.getMessage());
        }
    }

    private int estimateNarrationMs(String text, double speechRate) {
        int chars = text == null ? 0 : text.replaceAll("\\s+", "").length();
        double rate = speechRate <= 0.5 ? 1.0 : speechRate;
        int ms = (int) Math.round((chars / (4.6 * rate)) * 1000.0);
        return Math.max(1800, Math.min(12000, ms));
    }

    private byte[] renderStylizedMockFrame(int seq, String prompt, String caption, long seed) {
        int width = 1080;
        int height = 1920;
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        Color[][] palettes = {
                {new Color(18, 24, 52), new Color(78, 42, 132), new Color(255, 118, 168)},
                {new Color(12, 34, 48), new Color(22, 92, 118), new Color(110, 231, 183)},
                {new Color(38, 18, 34), new Color(138, 48, 66), new Color(251, 191, 36)},
                {new Color(16, 22, 38), new Color(49, 68, 128), new Color(125, 211, 252)},
                {new Color(28, 20, 44), new Color(92, 46, 116), new Color(244, 114, 182)}
        };
        Color[] pal = palettes[Math.abs((int) (seq + seed)) % palettes.length];
        g.setPaint(new GradientPaint(0, 0, pal[0], width, height, pal[1]));
        g.fillRect(0, 0, width, height);

        g.setColor(new Color(pal[2].getRed(), pal[2].getGreen(), pal[2].getBlue(), 60));
        g.fillOval(width / 2 - 330, 300, 660, 660);
        g.setColor(new Color(pal[2].getRed(), pal[2].getGreen(), pal[2].getBlue(), 130));
        g.fillOval(width / 2 - 210, 420, 420, 420);

        g.setColor(new Color(10, 12, 24, 165));
        int[] xs = {0, 240, 510, 780, 1080, 1080, 0};
        int[] ys = {1230, 1020, 1140, 960, 1185, 1920, 1920};
        g.fillPolygon(xs, ys, xs.length);

        g.setColor(new Color(0, 0, 0, 130));
        g.fillRoundRect(54, 72, 330, 78, 39, 39);
        g.setColor(pal[2]);
        g.setFont(new Font("SansSerif", Font.BOLD, 34));
        g.drawString("SCENE #" + seq + " · 1080P", 86, 122);

        g.setColor(new Color(15, 23, 42, 185));
        g.fillRoundRect(64, 1290, width - 128, 360, 36, 36);
        g.setColor(new Color(255, 255, 255, 190));
        g.setFont(new Font("SansSerif", Font.BOLD, 28));
        g.drawString("STORYBOARD FRAME (MOCK 1080x1920)", 100, 1352);

        g.setColor(new Color(226, 232, 240));
        g.setFont(new Font("SansSerif", Font.PLAIN, 26));
        drawWrappedText(g, prompt == null ? "" : prompt, 100, 1408, width - 200, 38, 5);

        if (StringUtils.hasText(caption)) {
            g.setColor(new Color(255, 255, 255, 235));
            g.setFont(new Font("SansSerif", Font.BOLD, 32));
            String shortCap = caption.length() > 26 ? caption.substring(0, 26) + "..." : caption;
            g.drawString(shortCap, 100, 1618);
        }

        g.dispose();
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(img, "png", baos);
            return baos.toByteArray();
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "编码本地分镜 PNG 失败");
        }
    }

    private void drawWrappedText(Graphics2D g, String text, int x, int y, int maxWidth, int lineHeight, int maxLines) {
        String[] words = text.split("\\s+");
        StringBuilder line = new StringBuilder();
        int lineCount = 0;
        for (String word : words) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (g.getFontMetrics().stringWidth(candidate) > maxWidth) {
                g.drawString(line.toString(), x, y + lineCount * lineHeight);
                lineCount++;
                if (lineCount >= maxLines) {
                    return;
                }
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(candidate);
            }
        }
        if (!line.isEmpty() && lineCount < maxLines) {
            g.drawString(line.toString(), x, y + lineCount * lineHeight);
        }
    }

    private byte[] synthesizeVoiceLikeWav(int durationMs, String voiceId) {
        int sampleRate = 22050;
        int numSamples = (int) ((durationMs / 1000.0) * sampleRate);
        int dataSize = numSamples * 2;
        ByteBuffer buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN);

        buf.put("RIFF".getBytes());
        buf.putInt(36 + dataSize);
        buf.put("WAVE".getBytes());
        buf.put("fmt ".getBytes());
        buf.putInt(16);
        buf.putShort((short) 1);
        buf.putShort((short) 1);
        buf.putInt(sampleRate);
        buf.putInt(sampleRate * 2);
        buf.putShort((short) 2);
        buf.putShort((short) 16);
        buf.put("data".getBytes());
        buf.putInt(dataSize);

        double baseFreq = 190.0 + (Math.abs(voiceId == null ? 0 : voiceId.hashCode()) % 110);
        for (int i = 0; i < numSamples; i++) {
            double t = (double) i / sampleRate;
            double syllableEnvelope = 0.5 + 0.5 * Math.sin(2.0 * Math.PI * 3.8 * t);
            double fade = Math.min(1.0, Math.min(i / 800.0, (numSamples - i) / 800.0));
            double wave = Math.sin(2.0 * Math.PI * baseFreq * t) * 0.6
                    + Math.sin(2.0 * Math.PI * (baseFreq * 1.5) * t) * 0.25;
            short sample = (short) (wave * syllableEnvelope * fade * 2800);
            buf.putShort(sample);
        }
        return buf.array();
    }
}

package com.clipflow.studio.ai;

import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 云端多模态生图与图生视频（I2V）适配器：
 * 1. 支持阿里云百炼（DashScope）：
 *    - 高速文生图（z-image-turbo / wan2.7-image / qwen-image-3.0）；
 *    - 异步图生视频（wan2.6-i2v-flash / wan2.2-i2v-flash，自动压缩首帧 Base64、轮询任务并拉取 MP4）；
 * 2. 支持智谱开放平台（BigModel CogVideoX-Flash）异步图生视频接口。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CloudVideoAndImageClient {

    private final ObjectMapper objectMapper;
    /** 国内百炼 DashScope / 智谱及阿里云 OSS 直连客户端（显式绕过本机 Clash 代理，杜绝代理超时与 EOF 断流） */
    private final HttpClient httpClient = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /**
     * 调用阿里云百炼多模态生图接口生成竖屏 9:16 分镜首帧图。
     */
    public byte[] generateBailianImage(String rawBaseUrl, String apiKey, String model, String prompt) {
        return generateBailianImage(rawBaseUrl, apiKey, model, prompt, "720*1280");
    }

    /**
     * 调用阿里云百炼多模态生图接口生成指定尺寸图像（如 720*1280 竖屏分镜图，或 1280*720 角色三视图设定图）。
     */
    public byte[] generateBailianImage(String rawBaseUrl, String apiKey, String model, String prompt, String size) {
        if (!StringUtils.hasText(apiKey)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "未配置阿里云百炼生图 API Key");
        }
        String host = normalizeDashScopeHost(rawBaseUrl);
        String effectiveModel = StringUtils.hasText(model) ? model.trim() : "z-image-turbo";
        String targetSize = StringUtils.hasText(size) ? size.trim() : "720*1280";

        Map<String, Object> payload = Map.of(
                "model", effectiveModel,
                "input", Map.of(
                        "messages", List.of(Map.of(
                                "role", "user",
                                "content", List.of(Map.of("text", prompt))
                        ))
                ),
                "parameters", Map.of("size", targetSize)
        );

        try {
            String reqJson = objectMapper.writeValueAsString(payload);
            int[] backoffMs = {1600, 3200, 5200};
            HttpResponse<String> resp = null;
            for (int attempt = 0; attempt <= backoffMs.length; attempt++) {
                HttpRequest req = HttpRequest.newBuilder(URI.create(host + "/api/v1/services/aigc/multimodal-generation/generation"))
                        .header("Authorization", "Bearer " + apiKey.trim())
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(60))
                        .POST(HttpRequest.BodyPublishers.ofString(reqJson))
                        .build();
                resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if ((resp.statusCode() == 429 || resp.statusCode() >= 500) && attempt < backoffMs.length) {
                    log.warn("百炼生图触发限流或繁忙 (HTTP {}), 第 {} 次自动退避重试...", resp.statusCode(), attempt + 1);
                    Thread.sleep(backoffMs[attempt]);
                    continue;
                }
                break;
            }
            if (resp.statusCode() == 429) {
                throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "百炼生图请求较密集触发限流，请稍后重试");
            }
            if (resp.statusCode() >= 400) {
                String detail = extractDashScopeMessage(resp.body());
                if (detail.contains("Arrearage") || detail.contains("overdue-payment")) {
                    throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                            "阿里云百炼账户余额不足（欠费），请充值或切换其他生图方式，也可直接本地上传角色图片");
                }
                throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                        "百炼生图失败 (HTTP " + resp.statusCode() + (StringUtils.hasText(detail) ? ": " + detail : "") + ")");
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode contentArr = root.path("output").path("choices").path(0).path("message").path("content");
            String imgUrl = null;
            if (contentArr.isArray()) {
                for (JsonNode item : contentArr) {
                    if (item.hasNonNull("image")) {
                        imgUrl = item.get("image").asText();
                        break;
                    }
                }
            }
            if (!StringUtils.hasText(imgUrl)) {
                throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "百炼生图未返回有效图片 URL: " + resp.body());
            }
            return downloadBinary(imgUrl, 45);
        } catch (BusinessException be) {
            throw be;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "百炼生图任务已取消");
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "调用百炼生图异常: " + ex.getMessage());
        }
    }

    /**
     * 调用云端图生视频（I2V）接口，将本地首帧图片转化为真正的动态视频（手部、眼神、头发、服饰与环境全动态）。
     */
    public byte[] generateImageToVideo(
            String provider,
            String rawBaseUrl,
            String apiKey,
            String model,
            String resolution,
            int durationSec,
            Path firstFramePath,
            String motionPrompt
    ) {
        if (!StringUtils.hasText(apiKey)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "当前方式需要配置图生视频 API Key，请在顶部「模型与方式管理」中填写");
        }
        String b64DataUri = encodeCompressedJpegDataUri(firstFramePath);
        if ("zhipu".equalsIgnoreCase(provider)) {
            return invokeZhipuCogVideoI2v(rawBaseUrl, apiKey.trim(), model, b64DataUri, motionPrompt);
        }
        return invokeBailianWanI2v(rawBaseUrl, apiKey.trim(), model, resolution, durationSec, b64DataUri, motionPrompt);
    }

    /**
     * 阿里云百炼通义万相异步图生视频（wan2.6-i2v-flash / wan2.2-i2v-flash）。
     */
    private byte[] invokeBailianWanI2v(
            String rawBaseUrl,
            String apiKey,
            String model,
            String resolution,
            int durationSec,
            String imgDataUri,
            String motionPrompt
    ) {
        String host = normalizeDashScopeHost(rawBaseUrl);
        String effectiveModel = StringUtils.hasText(model) ? model.trim() : "wan2.6-i2v-flash";
        String res = StringUtils.hasText(resolution) ? resolution.trim().toUpperCase() : "720P";
        int dur = durationSec > 0 ? Math.min(10, durationSec) : 5;

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("resolution", res);
        params.put("duration", dur);
        params.put("prompt_extend", false);
        params.put("audio", false);

        try {
            HttpResponse<String> submitResp = postBailianVideoTask(host, apiKey, effectiveModel, motionPrompt, imgDataUri, params);

            // 若提示词偶发触发百炼内容安全误判（HTTP 400 DataInspectionFailed），自动换用纯净镜头词重试一次
            if (submitResp.statusCode() == 400 && submitResp.body() != null && submitResp.body().contains("DataInspectionFailed")) {
                log.warn("百炼图生视频提示词触发审核误判，自动使用纯净运镜描述重试...");
                submitResp = postBailianVideoTask(host, apiKey, effectiveModel, "镜头轻柔缓慢推进，画面光影与细节自然微动，流畅柔和", imgDataUri, params);
            }

            if (submitResp.statusCode() >= 400) {
                log.warn("百炼图生视频提交返回 HTTP {}: {}", submitResp.statusCode(), submitResp.body());
                // 若首帧图片本身触发百炼审核误判（如食物汤汁/火焰特写误报 DataInspectionFailed），返回空字节交由调用方平滑降级为高清静态运镜，绝不中断整部视频合成
                if (submitResp.body() != null && submitResp.body().contains("DataInspectionFailed")) {
                    log.warn("首帧图片本身触发百炼审核误判，本镜自动降级为高清平滑推拉运镜");
                    return new byte[0];
                }
                if (submitResp.statusCode() == 429 || (submitResp.body() != null && submitResp.body().contains("Throttling"))) {
                    throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "百炼动态视频触发并发限流，请稍后点击节点重跑下游");
                }
                String detail = extractDashScopeMessage(submitResp.body());
                throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                        "提交百炼图生视频任务失败 (HTTP " + submitResp.statusCode() + (StringUtils.hasText(detail) ? ": " + detail : "") + ")");
            }
            JsonNode submitRoot = objectMapper.readTree(submitResp.body());
            String taskId = submitRoot.path("output").path("task_id").asText(null);
            if (!StringUtils.hasText(taskId)) {
                throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "百炼图生视频未返回任务编号");
            }
            log.info("已提交百炼图生视频任务: model={}, taskId={}", effectiveModel, taskId);

            // 异步轮询任务结果（每 4 秒查询一次，最长等待约 360 秒，兼容瞬时网络抖动重试）
            URI pollUri = URI.create(host + "/api/v1/tasks/" + taskId);
            for (int attempt = 1; attempt <= 90; attempt++) {
                Thread.sleep(4000);
                HttpResponse<String> pollResp;
                try {
                    HttpRequest pollReq = HttpRequest.newBuilder(pollUri)
                            .header("Authorization", "Bearer " + apiKey)
                            .timeout(Duration.ofSeconds(25))
                            .GET()
                            .build();
                    pollResp = httpClient.send(pollReq, HttpResponse.BodyHandlers.ofString());
                } catch (IOException pollIoEx) {
                    log.warn("轮询百炼视频状态瞬时网络波动 (taskId={}, attempt={}): {}", taskId, attempt, pollIoEx.getMessage());
                    continue;
                }
                JsonNode taskRoot = objectMapper.readTree(pollResp.body());
                JsonNode output = taskRoot.path("output");
                String status = output.path("task_status").asText("");
                if ("SUCCEEDED".equalsIgnoreCase(status)) {
                    String videoUrl = output.path("video_url").asText(null);
                    if (!StringUtils.hasText(videoUrl)) {
                        throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "百炼任务完成但未返回视频地址");
                    }
                    byte[] mp4Bytes = downloadBinary(videoUrl, 90);
                    log.info("百炼动态视频生成完成: taskId={}, size={} KB", taskId, mp4Bytes.length / 1024);
                    return mp4Bytes;
                }
                if ("FAILED".equalsIgnoreCase(status) || "CANCELED".equalsIgnoreCase(status)) {
                    String errCode = output.path("code").asText("");
                    String errMsg = output.path("message").asText(pollResp.body());
                    if (errCode.contains("DataInspection") || errMsg.contains("DataInspection") || errMsg.contains("inappropriate")) {
                        log.warn("百炼异步生成阶段触发内容审核误判 (taskId={})，本镜自动降级为高清平滑运镜", taskId);
                        return new byte[0];
                    }
                    throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "百炼图生视频失败: " + errMsg);
                }
            }
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "百炼图生视频排队超时，可直接点击「重跑下游」继续");
        } catch (BusinessException be) {
            throw be;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "图生视频轮询已被用户中断取消");
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "百炼图生视频网络异常: " + ex.getMessage());
        }
    }

    private HttpResponse<String> postBailianVideoTask(
            String host,
            String apiKey,
            String model,
            String prompt,
            String imgDataUri,
            Map<String, Object> params
    ) throws IOException, InterruptedException {
        Map<String, Object> payload = Map.of(
                "model", model,
                "input", Map.of(
                        "prompt", prompt,
                        "img_url", imgDataUri
                ),
                "parameters", params
        );
        String reqJson = objectMapper.writeValueAsString(payload);
        int[] backoffMs = {2000, 4000, 6000};
        HttpResponse<String> submitResp = null;
        for (int attempt = 0; attempt <= backoffMs.length; attempt++) {
            try {
                HttpRequest submitReq = HttpRequest.newBuilder(
                                URI.create(host + "/api/v1/services/aigc/video-generation/video-synthesis"))
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .header("X-DashScope-Async", "enable")
                        .timeout(Duration.ofSeconds(45))
                        .POST(HttpRequest.BodyPublishers.ofString(reqJson))
                        .build();
                submitResp = httpClient.send(submitReq, HttpResponse.BodyHandlers.ofString());
                if ((submitResp.statusCode() == 429 || submitResp.statusCode() >= 500) && attempt < backoffMs.length) {
                    log.warn("提交百炼视频任务触发限流或繁忙 (HTTP {}), 第 {} 次自动退避重试...", submitResp.statusCode(), attempt + 1);
                    Thread.sleep(backoffMs[attempt]);
                    continue;
                }
                return submitResp;
            } catch (IOException ioe) {
                if (attempt < backoffMs.length) {
                    log.warn("提交百炼视频网络波动 ({}), 第 {} 次重试...", ioe.getMessage(), attempt + 1);
                    Thread.sleep(backoffMs[attempt]);
                    continue;
                }
                throw ioe;
            }
        }
        return submitResp;
    }

    private String extractDashScopeMessage(String rawBody) {
        if (!StringUtils.hasText(rawBody)) {
            return "";
        }
        try {
            JsonNode n = objectMapper.readTree(rawBody);
            String code = n.path("code").asText("");
            String msg = n.path("message").asText("");
            return StringUtils.hasText(code) ? (code + " - " + msg) : msg;
        } catch (Exception ignored) {
            return "";
        }
    }

    /**
     * 智谱开放平台 CogVideoX-Flash 异步图生视频接口适配。
     */
    private byte[] invokeZhipuCogVideoI2v(
            String rawBaseUrl,
            String apiKey,
            String model,
            String imgDataUri,
            String motionPrompt
    ) {
        String base = StringUtils.hasText(rawBaseUrl)
                ? rawBaseUrl.trim().replaceAll("/+$", "")
                : "https://open.bigmodel.cn/api/paas/v4";
        String effectiveModel = StringUtils.hasText(model) ? model.trim() : "cogvideox-flash";

        Map<String, Object> payload = Map.of(
                "model", effectiveModel,
                "image_url", imgDataUri,
                "prompt", motionPrompt,
                "with_audio", false
        );

        try {
            String reqJson = objectMapper.writeValueAsString(payload);
            HttpRequest submitReq = HttpRequest.newBuilder(URI.create(base + "/videos/generations"))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(40))
                    .POST(HttpRequest.BodyPublishers.ofString(reqJson))
                    .build();

            HttpResponse<String> submitResp = httpClient.send(submitReq, HttpResponse.BodyHandlers.ofString());
            if (submitResp.statusCode() >= 400) {
                throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                        "提交智谱图生视频失败 (HTTP " + submitResp.statusCode() + "): " + submitResp.body());
            }
            String taskId = objectMapper.readTree(submitResp.body()).path("id").asText(null);
            if (!StringUtils.hasText(taskId)) {
                throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "智谱未返回异步任务 ID: " + submitResp.body());
            }

            URI pollUri = URI.create(base + "/async-result/" + taskId);
            for (int attempt = 1; attempt <= 60; attempt++) {
                Thread.sleep(4000);
                HttpRequest pollReq = HttpRequest.newBuilder(pollUri)
                        .header("Authorization", "Bearer " + apiKey)
                        .timeout(Duration.ofSeconds(20))
                        .GET()
                        .build();
                HttpResponse<String> pollResp = httpClient.send(pollReq, HttpResponse.BodyHandlers.ofString());
                JsonNode root = objectMapper.readTree(pollResp.body());
                String status = root.path("task_status").asText("");
                if ("SUCCESS".equalsIgnoreCase(status)) {
                    String videoUrl = root.path("video_result").path(0).path("url").asText(null);
                    if (!StringUtils.hasText(videoUrl)) {
                        throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "智谱任务成功但未返回视频地址");
                    }
                    return downloadBinary(videoUrl, 90);
                }
                if ("FAIL".equalsIgnoreCase(status)) {
                    throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "智谱图生视频失败: " + pollResp.body());
                }
            }
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "智谱图生视频等待超时");
        } catch (BusinessException be) {
            throw be;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "智谱图生视频已取消");
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "智谱图生视频调用异常: " + ex.getMessage());
        }
    }

    /**
     * 若用户填入的是百炼专属 MaaS 对话域名（*.maas.aliyuncs.com/compatible-mode/v1），自动归口至标准 DashScope 多模态网关域名。
     */
    static String normalizeDashScopeHost(String rawUrl) {
        if (!StringUtils.hasText(rawUrl) || rawUrl.contains("maas.aliyuncs.com")) {
            return "https://dashscope.aliyuncs.com";
        }
        String trimmed = rawUrl.trim().replaceAll("/+$", "");
        int idx = trimmed.indexOf("/compatible-mode");
        if (idx > 0) {
            trimmed = trimmed.substring(0, idx);
        }
        int apiIdx = trimmed.indexOf("/api/v1");
        if (apiIdx > 0) {
            trimmed = trimmed.substring(0, apiIdx);
        }
        return trimmed;
    }

    /**
     * 将本地分镜原画等比压缩为 540x960 轻量 JPEG Base64 Data URI（约 50~90KB），兼顾上传极速与五官构图清晰度。
     */
    private String encodeCompressedJpegDataUri(Path imgFile) {
        try {
            BufferedImage src = ImageIO.read(imgFile.toFile());
            if (src == null) {
                throw new IOException("无法解码首帧图片: " + imgFile);
            }
            int targetW = 540;
            int targetH = 960;
            BufferedImage scaled = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g2 = scaled.createGraphics();
            try {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g2.drawImage(src, 0, 0, targetW, targetH, null);
            } finally {
                g2.dispose();
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
            if (writers.hasNext()) {
                ImageWriter writer = writers.next();
                ImageWriteParam param = writer.getDefaultWriteParam();
                if (param.canWriteCompressed()) {
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(0.82f);
                }
                try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(baos)) {
                    writer.setOutput(ios);
                    writer.write(null, new IIOImage(scaled, null, null), param);
                } finally {
                    writer.dispose();
                }
            } else {
                ImageIO.write(scaled, "jpg", baos);
            }
            return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(baos.toByteArray());
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "编码图生视频首帧图片失败: " + ex.getMessage());
        }
    }

    private byte[] downloadBinary(String fileUrl, int timeoutSec) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(fileUrl))
                .timeout(Duration.ofSeconds(timeoutSec))
                .GET()
                .build();
        HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (resp.statusCode() >= 400 || resp.body() == null || resp.body().length == 0) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "下载远端生成资产失败 (HTTP " + resp.statusCode() + ")");
        }
        return resp.body();
    }
}

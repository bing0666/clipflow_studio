package com.clipflow.studio.ai;

import com.clipflow.studio.config.AiProperties;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 微软免费真人神经网络语音客户端（Edge-TTS 本地 CLI 封装）：
 * 无需任何 API Key，直接支持 zh-CN-YunxiNeural（沉稳旁白男声）、zh-CN-YunjianNeural（热血男主）、
 * zh-CN-XiaoxiaoNeural（清冷女主）等高质量中文多角色配音与语速倍率调节。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EdgeTtsClient {

    /** macOS / Linux 下 edge-tts 常见安装路径（含 uv tool / pipx / homebrew） */
    private static final List<String> COMMON_EDGE_TTS_PATHS = List.of(
            System.getProperty("user.home") + "/.local/bin/edge-tts",
            "/opt/homebrew/bin/edge-tts",
            "/usr/local/bin/edge-tts"
    );

    private final AiProperties aiProperties;

    /**
     * 调用本机 edge-tts 将台词合成为真人中文 MP3 文件。
     *
     * @param text       口播或角色对白文本
     * @param voiceId    角色绑定的微软神经网络音色 ID（如 zh-CN-YunxiNeural）
     * @param speechRate 语速倍率（如 1.15 自动转为 +15%）
     * @param outputMp3  输出 MP3 本地目标绝对路径
     */
    public void synthesizeToMp3(String text, String voiceId, double speechRate, Path outputMp3) {
        String configured = aiProperties.tts().edgeTtsPath();
        String executable = resolveExecutable(StringUtils.hasText(configured) ? configured : "edge-tts");
        if (executable == null) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                    "未找到本机 edge-tts 可执行文件。请执行 `uv tool install edge-tts` 或 `pip install edge-tts` 安装");
        }

        String safeVoice = normalizeEdgeVoice(voiceId, aiProperties.tts().defaultVoice());
        String rateArg = formatRatePercent(speechRate);
        String cleanText = (text == null ? "" : text.trim()).replaceAll("\\s+", " ");
        if (!StringUtils.hasText(cleanText)) {
            cleanText = "……";
        }

        // 注意：使用 --rate=+15% 单参数等号写法，防止负语速（如 -10%）被命令行误识别为短选项标志
        List<String> cmd = List.of(
                executable,
                "--voice", safeVoice,
                "--rate=" + rateArg,
                "--text", cleanText,
                "--write-media", outputMp3.toAbsolutePath().toString()
        );

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        try {
            Process process = pb.start();
            StringBuilder logOut = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    logOut.append(line).append('\n');
                }
            }

            boolean finished = process.waitFor(45, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "Edge-TTS 语音合成超时");
            }
            if (process.exitValue() != 0 || !Files.exists(outputMp3) || Files.size(outputMp3) == 0) {
                log.error("Edge-TTS 合成失败 (exit={}): {}", process.exitValue(), logOut);
                throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                        "Edge-TTS 语音合成失败 (exit=" + process.exitValue() + ")");
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "Edge-TTS 语音合成已被取消中断");
        } catch (BusinessException be) {
            throw be;
        } catch (IOException ioe) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "启动本机 Edge-TTS 失败: " + ioe.getMessage());
        }
    }

    /**
     * 将倍率（如 1.15、0.90、1.0）转换为 Edge-TTS 所需的百分比格式（+15%、-10%、+0%）。
     */
    static String formatRatePercent(double speechRate) {
        double clamped = Math.max(0.5, Math.min(2.0, speechRate <= 0 ? 1.0 : speechRate));
        int deltaPct = (int) Math.round((clamped - 1.0) * 100.0);
        return (deltaPct >= 0 ? "+" : "") + deltaPct + "%";
    }

    /**
     * 规范化音色名称：若角色绑定了非 Neural 音色名（如 OpenAI 的 alloy），自动回退为默认中文神经网络音色。
     */
    static String normalizeEdgeVoice(String voiceId, String defaultVoice) {
        String fallback = StringUtils.hasText(defaultVoice) ? defaultVoice : "zh-CN-YunxiNeural";
        if (!StringUtils.hasText(voiceId)) {
            return fallback;
        }
        String trimmed = voiceId.trim();
        return trimmed.contains("Neural") ? trimmed : fallback;
    }

    String resolveExecutable(String configuredPath) {
        if (StringUtils.hasText(configuredPath)) {
            Path direct = Path.of(configuredPath);
            if (direct.isAbsolute() || configuredPath.contains("/")) {
                return (Files.isRegularFile(direct) && Files.isExecutable(direct))
                        ? direct.toAbsolutePath().toString()
                        : null;
            }
            String pathEnv = System.getenv("PATH");
            if (StringUtils.hasText(pathEnv)) {
                for (String dir : pathEnv.split(File.pathSeparator)) {
                    if (!StringUtils.hasText(dir)) {
                        continue;
                    }
                    Path candidate = Path.of(dir, configuredPath);
                    if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                        return candidate.toAbsolutePath().toString();
                    }
                }
            }
        }
        if ("edge-tts".equals(configuredPath)) {
            for (String common : COMMON_EDGE_TTS_PATHS) {
                Path p = Path.of(common);
                if (Files.isRegularFile(p) && Files.isExecutable(p)) {
                    return p.toAbsolutePath().toString();
                }
            }
        }
        return null;
    }
}

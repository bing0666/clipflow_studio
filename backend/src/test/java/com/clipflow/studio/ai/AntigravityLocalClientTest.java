package com.clipflow.studio.ai;

import com.clipflow.studio.config.AiProperties;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.manager.LipSyncHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 本机 Antigravity 文本/生图桥接与 Edge-TTS 语音工具单元测试。
 */
class AntigravityLocalClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void cliModeShouldParseOfficialHeadlessJsonEnvelope(@TempDir Path tempDir) throws Exception {
        Path fakeAgy = tempDir.resolve("fake-agy.sh");
        String script = """
                #!/usr/bin/env bash
                cat << 'EOF'
                {"conversation_id":"conv-123","status":"SUCCESS","response":"{\\"newRollingSummary\\":\\"林风夜闯破庙获得星辰玉简\\",\\"entityDeltas\\":[]}","duration_seconds":1.2,"num_turns":1,"usage":{"input_tokens":120,"output_tokens":45,"total_tokens":165}}
                EOF
                """;
        Files.writeString(fakeAgy, script, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(fakeAgy, Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE
        ));

        AiProperties props = buildProps("cli", fakeAgy.toString(), "python3", "flash", "medium");
        AntigravityLocalClient client = new AntigravityLocalClient(props, objectMapper);

        AiGateway.LlmCallResult result = client.chatJson("只输出JSON", "测试分片正文");
        assertThat(result.content()).contains("林风夜闯破庙获得星辰玉简");
        assertThat(result.estimatedTokens()).isEqualTo(165);
    }

    @Test
    void generateImageShouldExtractSavedImageBytes(@TempDir Path tempDir) throws Exception {
        // 模拟本机 agy image-generator 子智能体产出真实 JPG 文件并返回路径信封
        Path fakeJpg = tempDir.resolve("anime_scene_01.jpg");
        byte[] sampleJpgBytes = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};
        Files.write(fakeJpg, sampleJpgBytes);

        Path fakeAgyImg = tempDir.resolve("fake-agy-img.sh");
        String script = """
                #!/usr/bin/env bash
                cat << 'EOF'
                {"conversation_id":"conv-img-1","status":"SUCCESS","response":"{\\"path\\":\\"%s\\"}"}
                EOF
                """.formatted(fakeJpg.toAbsolutePath().toString());
        Files.writeString(fakeAgyImg, script, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(fakeAgyImg, Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE
        ));

        AiProperties props = buildProps("cli", fakeAgyImg.toString(), "python3", "", "");
        AntigravityLocalClient client = new AntigravityLocalClient(props, objectMapper);

        AntigravityLocalClient.GeneratedImagePayload payload = client.generateImage("anime swordsman in rain");
        assertThat(payload.extension()).isEqualTo(".jpg");
        assertThat(payload.bytes()).isEqualTo(sampleJpgBytes);
    }

    @Test
    void edgeTtsHelpersShouldFormatRateAndVoiceCleanly() {
        assertThat(EdgeTtsClient.formatRatePercent(1.15)).isEqualTo("+15%");
        assertThat(EdgeTtsClient.formatRatePercent(0.85)).isEqualTo("-15%");
        assertThat(EdgeTtsClient.formatRatePercent(1.0)).isEqualTo("+0%");
        assertThat(EdgeTtsClient.normalizeEdgeVoice("zh-CN-XiaoxiaoNeural", "zh-CN-YunxiNeural"))
                .isEqualTo("zh-CN-XiaoxiaoNeural");
        assertThat(EdgeTtsClient.normalizeEdgeVoice("alloy", "zh-CN-YunxiNeural"))
                .isEqualTo("zh-CN-YunxiNeural");
    }

    @Test
    void lipSyncStabilizerShouldLockBackgroundAndPreserveMouthRegion() throws Exception {
        BufferedImage closed = new BufferedImage(200, 320, BufferedImage.TYPE_INT_RGB);
        Graphics2D gc = closed.createGraphics();
        gc.setColor(new Color(20, 30, 50));
        gc.fillRect(0, 0, 200, 320);
        gc.dispose();

        // 模拟 AI 开口编辑：全图存在轻微 JPEG 重编码噪点 (+3)，但嘴部中心区域存在显著开口颜色变化
        BufferedImage rawOpen = new BufferedImage(200, 320, BufferedImage.TYPE_INT_RGB);
        Graphics2D go = rawOpen.createGraphics();
        go.setColor(new Color(23, 33, 53));
        go.fillRect(0, 0, 200, 320);
        go.setColor(new Color(220, 90, 95));
        go.fillRect(88, 120, 24, 16);
        go.dispose();

        byte[] stabilizedBytes = LipSyncHelper.stabilizeTalkingFrameToPng(closed, rawOpen);
        assertThat(stabilizedBytes).isNotNull();
        BufferedImage merged = ImageIO.read(new ByteArrayInputStream(stabilizedBytes));

        // 远离嘴部的背景角点必须与闭口原画 100% 像素级一致（消除噪点闪烁）
        assertThat(merged.getRGB(8, 8)).isEqualTo(closed.getRGB(8, 8));
        // 嘴部中心区域应保留明显的张嘴色彩变化
        assertThat(merged.getRGB(100, 128)).isNotEqualTo(closed.getRGB(100, 128));
    }

    @Test
    void lipSyncPcmAnalyzerShouldExtractSyllableIntervalsWithBreathGaps() {
        // 构造 1.2s 8kHz PCM：前 0.4s 发音、中间 0.24s 停顿静音、后 0.56s 连续发音（验证音节自动闭合切分）
        int totalSamples = (int) (8000 * 1.2);
        ByteBuffer pcm = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < totalSamples; i++) {
            double t = i / 8000.0;
            boolean speaking = (t >= 0.08 && t < 0.40) || (t >= 0.64 && t < 1.12);
            short val = speaking ? (short) (Math.sin(2 * Math.PI * 220 * t) * 6000) : 0;
            pcm.putShort(val);
        }

        List<LipSyncHelper.MouthOpenWindow> windows = LipSyncHelper.computeWindowsFromPcm16Le(pcm.array(), 1.2);
        assertThat(windows).hasSizeGreaterThanOrEqualTo(2);
        String expr = LipSyncHelper.buildFfmpegEnableExpression(windows);
        assertThat(expr).contains("between(t,");
    }

    @Test
    void autoModeShouldFallbackToClearDiagnosticWhenNeitherCliNorSdkInstalled(@TempDir Path tempDir) {
        Path missingCli = tempDir.resolve("non-existent-agy");
        AiProperties props = buildProps("auto", missingCli.toString(), "python3", "", "");
        AntigravityLocalClient client = new AntigravityLocalClient(props, objectMapper);

        assertThatThrownBy(() -> client.chatJson("sys", "user"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("google-antigravity");
    }

    private AiProperties buildProps(String mode, String cliPath, String pythonPath, String model, String effort) {
        return new AiProperties(
                new AiProperties.LlmConfig(
                        "antigravity",
                        "https://api.deepseek.com/v1",
                        "",
                        "deepseek-chat",
                        "deepseek-chat",
                        6000,
                        2,
                        new AiProperties.AntigravityConfig(
                                mode, cliPath, pythonPath, model, "gemini-3.8-flash-low", effort, 30, 60
                        )
                ),
                new AiProperties.ImageConfig("antigravity", "", "", "flux", 4),
                new AiProperties.TtsConfig("edge", "", "", "edge-tts", "zh-CN-YunxiNeural", 6)
        );
    }
}

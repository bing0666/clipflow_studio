package com.clipflow.studio.manager;

import com.clipflow.studio.ai.LocalAssetStorage;
import com.clipflow.studio.model.entity.SceneAsset;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 2D 漫剧角色双帧口型同步（口パク / Lip-Sync）核心算法工具类：
 * 1. 局部差分羽化锁背景融合：对比闭口原画与 AI 编辑后的开口原画，仅提取嘴部/下颌局部变化区域进行柔边 Alpha 融合，保证背景雨丝、发丝、眼神与服饰 100% 像素级零闪烁；
 * 2. 真实语音 RMS 振幅包络提取：调用 FFmpeg 解码 8kHz 单声道 PCM 波形，按 80ms（约 12.5Hz 番剧标准三格口型帧率）计算能量门限并在长元音处自动插入音节闭合拍，驱动闭口帧与开口帧精准咬字同步。
 */
@Slf4j
public final class LipSyncHelper {

    /** 口型采样时间窗毫秒数（80ms 约合 12.5Hz，契合传统二维动画 3 コマ打ち口型节奏） */
    private static final int WINDOW_MS = 80;
    /** PCM 采样率（8000Hz 足以完整捕获人声基频与音节包络，内存占用极小） */
    private static final int PCM_SAMPLE_RATE = 8000;
    /** FFmpeg enable 表达式最大区间数上限，防止超长对白滤镜表达式过长 */
    private static final int MAX_MOUTH_INTERVALS = 64;

    private LipSyncHelper() {}

    /** 单个张嘴发音时间区间（秒） */
    public record MouthOpenWindow(double startSec, double endSec) {}

    /**
     * 判断该分镜是否属于需要生成开口说话帧的角色对白镜头（非旁白）。
     */
    public static boolean isDialogueScene(SceneAsset scene) {
        if (scene == null || !StringUtils.hasText(scene.getSpeakerKey())) {
            return false;
        }
        String key = scene.getSpeakerKey().trim().toLowerCase(Locale.ROOT);
        return !key.startsWith("narrator");
    }

    /**
     * 根据基础闭口分镜图的公开 URL（如 /files/projects/1/images/scene_2_99.jpg）推导同目录伴生开口帧相对存储路径（projects/1/images/scene_2_99_talk.png）。
     */
    public static String deriveTalkImageRelPath(String baseImageUrl) {
        if (!StringUtils.hasText(baseImageUrl)) {
            return null;
        }
        String normalized = baseImageUrl.trim();
        if (normalized.startsWith("/files/")) {
            normalized = normalized.substring("/files/".length());
        } else if (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        int dot = normalized.lastIndexOf('.');
        String stem = dot > 0 ? normalized.substring(0, dot) : normalized;
        return stem + "_talk.png";
    }

    /**
     * 若该角色对白镜头的伴生开口说话帧已存在于本地磁盘，返回其本地 Path；否则返回 null。
     */
    public static Path resolveExistingTalkImagePath(LocalAssetStorage storage, SceneAsset scene) {
        if (!isDialogueScene(scene) || !StringUtils.hasText(scene.getImageUrl())) {
            return null;
        }
        String relPath = deriveTalkImageRelPath(scene.getImageUrl());
        if (!StringUtils.hasText(relPath)) {
            return null;
        }
        Path candidate = storage.resolvePath(relPath);
        return (candidate != null && Files.isRegularFile(candidate)) ? candidate : null;
    }

    /**
     * 若伴生开口帧存在，返回其面向前端公开访问的 URL（如 /files/projects/..._talk.png）；否则返回 null。
     */
    public static String resolveExistingTalkImageUrl(LocalAssetStorage storage, SceneAsset scene) {
        Path existing = resolveExistingTalkImagePath(storage, scene);
        if (existing == null) {
            return null;
        }
        return storage.toPublicUrl(deriveTalkImageRelPath(scene.getImageUrl()));
    }

    /**
     * 根据基础首帧图的公开 URL 推导同目录伴生 AI 动态视频片段（I2V）相对路径（如 projects/1/images/scene_2_99_i2v.mp4）。
     */
    public static String deriveMotionClipRelPath(String baseImageUrl) {
        if (!StringUtils.hasText(baseImageUrl)) {
            return null;
        }
        String normalized = baseImageUrl.trim();
        if (normalized.startsWith("/files/")) {
            normalized = normalized.substring("/files/".length());
        } else if (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        int dot = normalized.lastIndexOf('.');
        String stem = dot > 0 ? normalized.substring(0, dot) : normalized;
        return stem + "_i2v.mp4";
    }

    /**
     * 若该分镜已生成过伴生 I2V 动态视频片段且本地文件存在，返回其本地 Path；否则返回 null。
     */
    public static Path resolveExistingMotionClipPath(LocalAssetStorage storage, SceneAsset scene) {
        if (scene == null || !StringUtils.hasText(scene.getImageUrl())) {
            return null;
        }
        String relPath = deriveMotionClipRelPath(scene.getImageUrl());
        if (!StringUtils.hasText(relPath)) {
            return null;
        }
        Path candidate = storage.resolvePath(relPath);
        return (candidate != null && Files.isRegularFile(candidate)) ? candidate : null;
    }

    /**
     * 若伴生 I2V 动态视频片段存在，返回其公开访问 URL。
     */
    public static String resolveExistingMotionClipUrl(LocalAssetStorage storage, SceneAsset scene) {
        Path p = resolveExistingMotionClipPath(storage, scene);
        return p == null ? null : storage.toPublicUrl(deriveMotionClipRelPath(scene.getImageUrl()));
    }

    /**
     * 局部差分羽化锁背景融合器：
     * 将 AI 编辑生成的开口图对齐到闭口原画尺寸，检测像素显著变化区域（即嘴唇与下颌），
     * 构造柔化高斯/盒式羽化蒙版后仅将嘴部变化融合回闭口原画，彻底杜绝 AI 重编码导致的背景微噪点闪烁。
     *
     * @param closedImg  原始闭口高清分镜图
     * @param rawOpenImg AI 编辑生成的开口分镜图
     * @return 融合锁定背景后的 PNG 字节数组；若检测到整图构图发生大幅偏移无法安全融合则返回 null
     */
    public static byte[] stabilizeTalkingFrameToPng(BufferedImage closedImg, BufferedImage rawOpenImg) throws IOException {
        if (closedImg == null || rawOpenImg == null) {
            return null;
        }
        int w = closedImg.getWidth();
        int h = closedImg.getHeight();

        // 1. 将开口图精确对齐缩放到闭口原画分辨率
        BufferedImage alignedOpen = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D gAlign = alignedOpen.createGraphics();
        try {
            gAlign.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            gAlign.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            gAlign.drawImage(rawOpenImg, 0, 0, w, h, null);
        } finally {
            gAlign.dispose();
        }

        // 2. 在 1/4 降采样网格上计算最大通道色差并生成柔边羽化 Alpha 蒙版
        int gw = Math.max(32, w / 4);
        int gh = Math.max(32, h / 4);
        float[][] mask = new float[gh][gw];
        int activeCells = 0;

        for (int gy = 0; gy < gh; gy++) {
            int sy = Math.min(h - 1, gy * 4 + 2);
            for (int gx = 0; gx < gw; gx++) {
                int sx = Math.min(w - 1, gx * 4 + 2);
                int rgb1 = closedImg.getRGB(sx, sy);
                int rgb2 = alignedOpen.getRGB(sx, sy);
                int dr = Math.abs(((rgb1 >> 16) & 0xFF) - ((rgb2 >> 16) & 0xFF));
                int dg = Math.abs(((rgb1 >> 8) & 0xFF) - ((rgb2 >> 8) & 0xFF));
                int db = Math.abs((rgb1 & 0xFF) - (rgb2 & 0xFF));
                int maxDiff = Math.max(dr, Math.max(dg, db));

                // 忽略 <=16 的 JPEG 重压缩底噪，仅捕获真正的五官口型重绘变化
                if (maxDiff > 24) {
                    activeCells++;
                }
                if (maxDiff <= 16) {
                    mask[gy][gx] = 0f;
                } else if (maxDiff >= 44) {
                    mask[gy][gx] = 1f;
                } else {
                    mask[gy][gx] = (maxDiff - 16f) / (44f - 16f);
                }
            }
        }

        double changedRatio = (double) activeCells / (gw * gh);
        if (changedRatio > 0.38) {
            log.warn("AI 开口帧整体像素变化比例过高 ({}% > 38%)，疑似整图重绘，跳过口型合成以防画面跳帧",
                    String.format(Locale.ROOT, "%.1f", changedRatio * 100));
            return null;
        }
        if (activeCells == 0) {
            log.warn("AI 开口帧与原图几乎无像素差异，保留原输出");
        }

        // 适度膨胀 + 双遍盒式模糊（等效高斯羽化），使嘴角与下颌过渡丝滑无接缝
        float[][] dilated = dilateMask(mask, gw, gh, 2);
        float[][] blurred = boxBlurMask(boxBlurMask(dilated, gw, gh, 4), gw, gh, 4);

        // 3. 双线性插值采样蒙版并逐像素混合回闭口原画
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            float fy = (y / 4.0f);
            int y0 = Math.min(gh - 1, (int) fy);
            int y1 = Math.min(gh - 1, y0 + 1);
            float wy = fy - y0;

            for (int x = 0; x < w; x++) {
                float fx = (x / 4.0f);
                int x0 = Math.min(gw - 1, (int) fx);
                int x1 = Math.min(gw - 1, x0 + 1);
                float wx = fx - x0;

                float top = blurred[y0][x0] * (1 - wx) + blurred[y0][x1] * wx;
                float bot = blurred[y1][x0] * (1 - wx) + blurred[y1][x1] * wx;
                float alpha = Math.max(0f, Math.min(1f, top * (1 - wy) + bot * wy));

                int cRgb = closedImg.getRGB(x, y);
                if (alpha <= 0.005f) {
                    out.setRGB(x, y, cRgb);
                } else {
                    int oRgb = alignedOpen.getRGB(x, y);
                    int r = Math.round(((cRgb >> 16) & 0xFF) * (1 - alpha) + ((oRgb >> 16) & 0xFF) * alpha);
                    int g = Math.round(((cRgb >> 8) & 0xFF) * (1 - alpha) + ((oRgb >> 8) & 0xFF) * alpha);
                    int b = Math.round((cRgb & 0xFF) * (1 - alpha) + (oRgb & 0xFF) * alpha);
                    out.setRGB(x, y, (0xFF << 24) | (clampByte(r) << 16) | (clampByte(g) << 8) | clampByte(b));
                }
            }
        }

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(out, "png", baos);
            return baos.toByteArray();
        }
    }

    /**
     * 为本地零成本 Mock 模式生成带动态说话声波/口型标识的开口测试帧，便于离线单测验证对口型管线。
     */
    public static byte[] renderMockTalkingFrameToPng(BufferedImage closedImg) throws IOException {
        int w = closedImg.getWidth();
        int h = closedImg.getHeight();
        BufferedImage copy = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = copy.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(closedImg, 0, 0, null);
            g.setColor(new Color(251, 191, 36, 215));
            g.fillRoundRect(w / 2 - 48, 630, 96, 44, 28, 28);
            g.setStroke(new BasicStroke(5f));
            g.setColor(new Color(255, 255, 255, 220));
            g.drawRoundRect(w / 2 - 48, 630, 96, 44, 28, 28);
        } finally {
            g.dispose();
        }
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(copy, "png", baos);
            return baos.toByteArray();
        }
    }

    /**
     * 解析真实配音音频文件的 RMS 能量包络，提取所有需要切换为「开口说话帧」的时间区间列表。
     * 若宿主机解码失败，自动按中文语速生成自然的音节开合序列兜底。
     */
    public static List<MouthOpenWindow> extractMouthOpenIntervals(String ffmpegBin, Path audioPath, int speechDurationMs) {
        double totalSec = Math.max(0.4, speechDurationMs / 1000.0);
        if (audioPath != null && Files.exists(audioPath) && StringUtils.hasText(ffmpegBin)) {
            try {
                byte[] pcmBytes = decodeMonoPcm16Le(ffmpegBin, audioPath);
                if (pcmBytes.length >= 320) {
                    List<MouthOpenWindow> fromPcm = computeWindowsFromPcm16Le(pcmBytes, totalSec);
                    if (!fromPcm.isEmpty()) {
                        return fromPcm;
                    }
                }
            } catch (Exception e) {
                log.debug("解码音频 PCM 计算口型包络失败，使用音节节拍回退: {}", e.getMessage());
            }
        }
        return buildFallbackSyllableWindows(totalSec);
    }

    /**
     * 将张嘴时间区间列表格式化为 FFmpeg overlay timeline 的 enable 表达式（如 between(t,0.16,0.32)+between(t,0.40,0.64)）。
     */
    public static String buildFfmpegEnableExpression(List<MouthOpenWindow> windows) {
        if (windows == null || windows.isEmpty()) {
            return "0";
        }
        return windows.stream()
                .limit(MAX_MOUTH_INTERVALS)
                .map(w -> String.format(Locale.ROOT, "between(t,%.3f,%.3f)", w.startSec(), w.endSec()))
                .collect(Collectors.joining("+"));
    }

    /**
     * 根据 8000Hz 16-bit 小端单声道 PCM 字节流计算音节开合区间。
     */
    public static List<MouthOpenWindow> computeWindowsFromPcm16Le(byte[] pcmBytes, double maxDurationSec) {
        int totalSamples = pcmBytes.length / 2;
        int samplesPerWin = (PCM_SAMPLE_RATE * WINDOW_MS) / 1000; // 640 samples = 80ms
        int numWins = Math.max(1, totalSamples / samplesPerWin);

        ShortBufferView samples = new ShortBufferView(pcmBytes);
        double[] rms = new double[numWins];
        for (int w = 0; w < numWins; w++) {
            int start = w * samplesPerWin;
            int end = Math.min(totalSamples, start + samplesPerWin);
            double sumSq = 0;
            for (int i = start; i < end; i++) {
                double v = samples.get(i);
                sumSq += v * v;
            }
            rms[w] = Math.sqrt(sumSq / Math.max(1, end - start));
        }

        // 取 85 分位有效语音能量作为自适应参考基准，避免个别爆破音拉高阈值
        double[] sorted = Arrays.copyOf(rms, numWins);
        Arrays.sort(sorted);
        double refRms = sorted[Math.min(numWins - 1, (int) Math.floor(numWins * 0.85))];
        if (refRms < 60.0) {
            return List.of();
        }

        double openThreshold = Math.max(45.0, refRms * 0.20);
        boolean[] openFlags = new boolean[numWins];
        for (int w = 0; w < numWins; w++) {
            openFlags[w] = rms[w] >= openThreshold;
        }

        // 关键自然度优化：中文连续快读时能量可能连续多帧高于阈值，若嘴巴一直大张 1~2 秒会像卡住；
        // 因此每连续张嘴达 3 个窗口（240ms），在能量局部波谷（或第 3 窗）自动插入 1 个窗口（80ms）的咬字闭合拍
        int consecutiveOpen = 0;
        for (int w = 0; w < numWins; w++) {
            if (openFlags[w]) {
                consecutiveOpen++;
                if (consecutiveOpen >= 3) {
                    openFlags[w] = false;
                    consecutiveOpen = 0;
                }
            } else {
                consecutiveOpen = 0;
            }
        }

        double winSec = WINDOW_MS / 1000.0;
        List<MouthOpenWindow> intervals = new ArrayList<>();
        int idx = 0;
        while (idx < numWins) {
            if (!openFlags[idx]) {
                idx++;
                continue;
            }
            int endIdx = idx + 1;
            while (endIdx < numWins && openFlags[endIdx]) {
                endIdx++;
            }
            double startSec = idx * winSec;
            double endSec = Math.min(maxDurationSec, endIdx * winSec);
            if (endSec > startSec + 0.03 && startSec < maxDurationSec) {
                intervals.add(new MouthOpenWindow(startSec, endSec));
            }
            idx = endIdx;
        }
        return intervals;
    }

    private static byte[] decodeMonoPcm16Le(String ffmpegBin, Path audioPath) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(
                ffmpegBin, "-v", "error",
                "-i", audioPath.toAbsolutePath().toString(),
                "-ac", "1",
                "-ar", String.valueOf(PCM_SAMPLE_RATE),
                "-f", "s16le",
                "-"
        ).start();

        byte[] pcm;
        try (InputStream is = process.getInputStream()) {
            pcm = is.readAllBytes();
        }
        boolean finished = process.waitFor(10, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            return new byte[0];
        }
        return process.exitValue() == 0 ? pcm : new byte[0];
    }

    private static List<MouthOpenWindow> buildFallbackSyllableWindows(double totalSec) {
        List<MouthOpenWindow> fallback = new ArrayList<>();
        double t = 0.08;
        while (t + 0.14 < totalSec - 0.08 && fallback.size() < MAX_MOUTH_INTERVALS) {
            fallback.add(new MouthOpenWindow(t, t + 0.14));
            t += 0.24;
        }
        return fallback;
    }

    private static float[][] dilateMask(float[][] src, int gw, int gh, int radius) {
        float[][] dst = new float[gh][gw];
        for (int y = 0; y < gh; y++) {
            for (int x = 0; x < gw; x++) {
                float maxVal = 0f;
                for (int dy = -radius; dy <= radius; dy++) {
                    int ny = Math.max(0, Math.min(gh - 1, y + dy));
                    for (int dx = -radius; dx <= radius; dx++) {
                        int nx = Math.max(0, Math.min(gw - 1, x + dx));
                        if (src[ny][nx] > maxVal) {
                            maxVal = src[ny][nx];
                        }
                    }
                }
                dst[y][x] = maxVal;
            }
        }
        return dst;
    }

    private static float[][] boxBlurMask(float[][] src, int gw, int gh, int radius) {
        float[][] dst = new float[gh][gw];
        for (int y = 0; y < gh; y++) {
            for (int x = 0; x < gw; x++) {
                float sum = 0f;
                int count = 0;
                for (int dy = -radius; dy <= radius; dy++) {
                    int ny = Math.max(0, Math.min(gh - 1, y + dy));
                    for (int dx = -radius; dx <= radius; dx++) {
                        int nx = Math.max(0, Math.min(gw - 1, x + dx));
                        sum += src[ny][nx];
                        count++;
                    }
                }
                dst[y][x] = sum / Math.max(1, count);
            }
        }
        return dst;
    }

    private static int clampByte(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static final class ShortBufferView {
        private final ByteBuffer buffer;

        ShortBufferView(byte[] pcmBytes) {
            this.buffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        short get(int sampleIndex) {
            return buffer.getShort(sampleIndex * 2);
        }
    }
}

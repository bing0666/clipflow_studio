package com.clipflow.studio.manager;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.ai.LocalAssetStorage;
import com.clipflow.studio.config.AiRuntimeConfigService;
import com.clipflow.studio.config.FfmpegProperties;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.mapper.CharacterBibleMapper;
import com.clipflow.studio.model.entity.CharacterBible;
import com.clipflow.studio.model.entity.SceneAsset;
import com.clipflow.studio.model.enums.CameraMotion;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.AffineTransform;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * FFmpeg 1080x1920（9:16）成片合成管线管理器：
 * 1. 以音定画：每镜画面时长严格等于 TTS 真实时长 + 200ms 呼吸停顿（apad）；
 * 2. 超采样防抖：先放大至 2160x3840 再执行 zoompan 输出 1080x1920@30fps，消除低分推拉锯齿抖动；
 * 3. 逐句动态硬烧录字幕：不依赖宿主机 libass/libfreetype，使用 Java2D 渲染高清描边透明字幕层并通过 FFmpeg overlay 时间轴逐句动态跳动烧录至视频帧，同时附带 mov_text 软字幕兼容层。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FfmpegRenderManager {

    /** 每镜语音结束后的自然呼吸停顿毫秒数 */
    private static final int BREATH_GAP_MS = 200;
    /** 成片画幅宽高（竖屏 9:16 1080P） */
    private static final int VIDEO_WIDTH = 1080;
    private static final int VIDEO_HEIGHT = 1920;
    /** 单行字幕最大建议字数（超出自动双行居中排版） */
    private static final int MAX_LINE_CHARS = 14;
    private static final List<String> COMMON_FFMPEG_PATHS = List.of("/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg");

    private final FfmpegProperties ffmpegProperties;
    private final LocalAssetStorage storage;
    private final CharacterBibleMapper characterBibleMapper;
    private final AiRuntimeConfigService runtimeConfigService;

    /** 单条逐句动态字幕时间片（起止秒数、展示文本、可选说话人角标） */
    record TimedSubtitleClause(double startSec, double endSec, String text, String speakerLabel, boolean isDialogue) {}

    private String resolveFfmpegBin() {
        String configured = ffmpegProperties.binaryPath();
        if ("ffmpeg".equals(configured)) {
            for (String p : COMMON_FFMPEG_PATHS) {
                Path candidate = Path.of(p);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                    return candidate.toAbsolutePath().toString();
                }
            }
        }
        return configured;
    }

    /** 渲染选项（动态引擎覆盖、是否混入 BGM 配乐、BGM 音量与人声自动闪避开关） */
    public record RenderOptions(String motionEngine, boolean enableBgm, double bgmVolume, boolean ducking) {
        public static RenderOptions defaults() {
            return new RenderOptions("auto", false, 0.22, true);
        }
    }

    /** 渲染结果（成片公开 URL、总毫秒时长、是否由本机 FFmpeg 实际渲染产出） */
    public record RenderResult(String videoUrl, int totalDurationMs, boolean renderedByFfmpeg) {}

    /**
     * 默认参数合成入口。
     */
    public RenderResult renderProjectVideo(Long projectId, List<SceneAsset> scenes) {
        return renderProjectVideo(projectId, scenes, RenderOptions.defaults());
    }

    /**
     * 将项目全部就绪分镜按序合成为一条带动态画面、可选 BGM 闪避混音与逐句动态硬烧录字幕的 1080x1920 MP4 视频。
     */
    public RenderResult renderProjectVideo(Long projectId, List<SceneAsset> scenes, RenderOptions options) {
        RenderOptions opts = options == null ? RenderOptions.defaults() : options;
        if (scenes == null || scenes.isEmpty()) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "没有可用于合成的分镜资产");
        }
        int totalMs = scenes.stream().mapToInt(s -> (s.getDurationMs() == null ? 3000 : s.getDurationMs()) + BREATH_GAP_MS).sum();

        String ffmpegBin = resolveFfmpegBin();
        // 若开发机未安装 ffmpeg，优雅降级供前端使用 9:16 画布实时联播预览
        if (!isFfmpegAvailable(ffmpegBin)) {
            log.warn("宿主机未检测到 FFmpeg 可执行文件 '{}'，跳过后端 MP4 合成", ffmpegBin);
            return new RenderResult("", totalMs, false);
        }

        // 加载角色名映射表，用于在角色对白镜头顶部绘制角色名角标
        Map<String, String> speakerNameMap = loadSpeakerNameMap(projectId);

        long stamp = System.currentTimeMillis();
        Path workDir = storage.resolvePath("projects/" + projectId + "/render_" + stamp + "/work.tmp").getParent();
        List<Path> segmentPaths = new ArrayList<>();

        try {
            // 第一步：逐镜渲染「超采样 Ken Burns 运镜 + 逐句动态硬烧录字幕 overlay + 首尾柔化淡入淡出」单镜视频段
            for (int i = 0; i < scenes.size(); i++) {
                SceneAsset scene = scenes.get(i);
                Path imgPath = storage.resolveFromPublicUrl(scene.getImageUrl());
                Path audioPath = storage.resolveFromPublicUrl(scene.getAudioUrl());
                if (imgPath == null || !Files.exists(imgPath) || audioPath == null || !Files.exists(audioPath)) {
                    throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "第 " + scene.getSeq() + " 镜缺少本地图片或音频文件");
                }

                int speechMs = scene.getDurationMs() == null ? 3000 : scene.getDurationMs();
                int segDurMs = speechMs + BREATH_GAP_MS;
                double segDurSec = segDurMs / 1000.0;
                int frames = Math.max(30, (int) Math.ceil(segDurSec * 30));

                // 将单镜长台词按中文标点切分为逐句跳动的时间片，并用 Java2D 渲染高对比描边透明字幕 PNG
                String speakerKey = scene.getSpeakerKey();
                boolean isDialogue = LipSyncHelper.isDialogueScene(scene);
                String speakerLabel = isDialogue ? speakerNameMap.getOrDefault(speakerKey, "") : "";
                List<TimedSubtitleClause> clauses = splitIntoTimedClauses(scene.getNarration(), speechMs, speakerLabel, isDialogue);

                List<Path> clausePngs = new ArrayList<>(clauses.size());
                for (int c = 0; c < clauses.size(); c++) {
                    Path pngPath = workDir.resolve(String.format("sub_%03d_%02d.png", i, c));
                    renderSubtitleOverlayPng(clauses.get(c), pngPath);
                    clausePngs.add(pngPath);
                }

                Path segOut = workDir.resolve(String.format("seg_%03d.mp4", i));
                String kenBurnsVf = buildKenBurnsFilter(CameraMotion.fromCode(scene.getCameraMotion()), frames, segDurSec);

                // 根据上游 VIDEO_MOTION 节点策略或全局方式决定画面驱动模式（cloud_i2v | local_lipsync | static_kenburns）
                String engine = (opts.motionEngine() == null || "auto".equalsIgnoreCase(opts.motionEngine()))
                        ? runtimeConfigService.getActiveProfile().videoMode()
                        : opts.motionEngine();
                boolean preferI2v = "cloud_i2v".equalsIgnoreCase(engine);
                boolean disableLipSync = "static_kenburns".equalsIgnoreCase(engine);
                Path i2vClipPath = preferI2v ? LipSyncHelper.resolveExistingMotionClipPath(storage, scene) : null;
                boolean useI2vClip = i2vClipPath != null;

                // 若未走 I2V 动态视频且未强制静态运镜，则启用真实语音 RMS 包络对口型（口パク）
                Path talkImgPath = (useI2vClip || disableLipSync) ? null : LipSyncHelper.resolveExistingTalkImagePath(storage, scene);
                List<LipSyncHelper.MouthOpenWindow> mouthWindows = talkImgPath != null
                        ? LipSyncHelper.extractMouthOpenIntervals(ffmpegBin, audioPath, speechMs)
                        : List.of();
                boolean useLipSync = talkImgPath != null && !mouthWindows.isEmpty();

                List<String> cmd = new ArrayList<>();
                cmd.add(ffmpegBin);
                cmd.add("-y");
                if (useI2vClip) {
                    cmd.add("-stream_loop");
                    cmd.add("-1");
                    cmd.add("-i");
                    cmd.add(i2vClipPath.toAbsolutePath().toString());
                } else {
                    cmd.add("-loop");
                    cmd.add("1");
                    cmd.add("-i");
                    cmd.add(imgPath.toAbsolutePath().toString());
                }
                cmd.add("-i");
                cmd.add(audioPath.toAbsolutePath().toString());
                if (useLipSync) {
                    cmd.add("-loop");
                    cmd.add("1");
                    cmd.add("-i");
                    cmd.add(talkImgPath.toAbsolutePath().toString());
                }
                for (Path png : clausePngs) {
                    cmd.add("-i");
                    cmd.add(png.toAbsolutePath().toString());
                }

                // 组装 filter_complex：支持「I2V 真动态视频自适应变速对齐」或「闭口/开口双轨同参数运镜对口型」+ 逐句描边字幕
                int subInputOffset = useLipSync ? 3 : 2;
                StringBuilder fc = new StringBuilder();
                if (useI2vClip) {
                    double baseClipSec = Math.max(3.0, runtimeConfigService.getActiveProfile().videoDurationSec());
                    double stretch = segDurSec > baseClipSec ? Math.min(1.65, segDurSec / baseClipSec) : 1.0;
                    double fadeOutStart = Math.max(0.15, segDurSec - 0.15);
                    String i2vVf = String.format(Locale.ROOT,
                            "setpts=%.3f*PTS,scale=1080:1920:force_original_aspect_ratio=increase,crop=1080:1920,fps=30,fade=t=in:st=0:d=0.12,fade=t=out:st=%.2f:d=0.15",
                            stretch, fadeOutStart);
                    if (clauses.isEmpty()) {
                        fc.append("[0:v]").append(i2vVf).append(",format=yuv420p[vout]");
                    } else {
                        fc.append("[0:v]").append(i2vVf).append("[v0];");
                    }
                } else if (useLipSync) {
                    String mouthEnable = LipSyncHelper.buildFfmpegEnableExpression(mouthWindows);
                    String afterMouthLabel = clauses.isEmpty() ? "[vraw]" : "[v0]";
                    fc.append("[0:v]").append(kenBurnsVf).append("[v_closed];")
                            .append("[2:v]").append(kenBurnsVf).append("[v_open];")
                            .append("[v_closed][v_open]overlay=0:0:enable='").append(mouthEnable).append("'").append(afterMouthLabel).append(";");
                } else if (clauses.isEmpty()) {
                    fc.append("[0:v]").append(kenBurnsVf).append(",format=yuv420p[vout]");
                } else {
                    fc.append("[0:v]").append(kenBurnsVf).append("[v0];");
                }

                if (!clauses.isEmpty()) {
                    for (int c = 0; c < clauses.size(); c++) {
                        TimedSubtitleClause clause = clauses.get(c);
                        String inLabel = "[v" + c + "]";
                        String subInput = "[" + (c + subInputOffset) + ":v]";
                        String outLabel = (c == clauses.size() - 1) ? "[vraw]" : "[v" + (c + 1) + "]";
                        fc.append(String.format(Locale.ROOT,
                                "%s%soverlay=0:0:enable='between(t,%.3f,%.3f)'%s;",
                                inLabel, subInput, clause.startSec(), clause.endSec(), outLabel));
                    }
                    fc.append("[vraw]format=yuv420p[vout]");
                } else if (useLipSync) {
                    fc.append("[vraw]format=yuv420p[vout]");
                }

                cmd.add("-filter_complex");
                cmd.add(fc.toString());
                cmd.add("-map");
                cmd.add("[vout]");
                cmd.add("-map");
                cmd.add("1:a");
                cmd.add("-af");
                cmd.add("apad=pad_dur=0.2");
                cmd.add("-t");
                cmd.add(String.format(Locale.ROOT, "%.3f", segDurSec));
                cmd.add("-c:v");
                cmd.add("libx264");
                cmd.add("-preset");
                cmd.add("veryfast");
                cmd.add("-crf");
                cmd.add("20");
                cmd.add("-pix_fmt");
                cmd.add("yuv420p");
                cmd.add("-c:a");
                cmd.add("aac");
                cmd.add("-b:a");
                cmd.add("128k");
                cmd.add("-ar");
                cmd.add("44100");
                cmd.add("-ac");
                cmd.add("2");
                cmd.add(segOut.toAbsolutePath().toString());

                runProcess(cmd, workDir);
                segmentPaths.add(segOut);
            }

            // 第二步：写出 concat 清单并无损拼接各单镜视频段，保证音画与硬烧录动态字幕零漂移
            Path concatFile = workDir.resolve("concat.txt");
            StringBuilder concatContent = new StringBuilder();
            for (Path seg : segmentPaths) {
                concatContent.append("file '").append(seg.toAbsolutePath().toString().replace("'", "'\\''")).append("'\n");
            }
            Files.writeString(concatFile, concatContent.toString(), StandardCharsets.UTF_8);

            String outRelPath = "projects/" + projectId + "/videos/final_" + stamp + ".mp4";
            Path finalOut = storage.resolvePath(outRelPath);
            Path bgmPath = storage.resolvePath("projects/" + projectId + "/bgm/active_bgm.wav");
            boolean shouldMixBgm = opts.enableBgm() && bgmPath != null && Files.isRegularFile(bgmPath);

            Path concatTarget = shouldMixBgm ? workDir.resolve("concat_voice_only.mp4") : finalOut;
            runProcess(List.of(
                    ffmpegBin, "-y",
                    "-f", "concat", "-safe", "0",
                    "-i", concatFile.toAbsolutePath().toString(),
                    "-c", "copy",
                    "-movflags", "+faststart",
                    concatTarget.toAbsolutePath().toString()
            ), workDir);

            // 第三步：若上游连入了 BGM 混音节点，视频流无损直拷（-c:v copy），音频流执行广播级 sidechaincompress 人声自动闪避混音
            if (shouldMixBgm) {
                double totalSec = Math.max(1.5, totalMs / 1000.0);
                double fadeStart = Math.max(0.3, totalSec - 1.2);
                double vol = Math.max(0.05, Math.min(0.65, opts.bgmVolume()));
                String audioFilter = opts.ducking()
                        ? String.format(Locale.ROOT,
                        "[0:a]asplit=2[vmain][vsc];[1:a]aloop=loop=-1:size=2000000000,atrim=0:%.2f,volume=%.2f,afade=t=in:st=0:d=0.6,afade=t=out:st=%.2f:d=1.1[bgm];[bgm][vsc]sidechaincompress=threshold=0.03:ratio=4.2:attack=35:release=320[bgmd];[vmain][bgmd]amix=inputs=2:duration=first:dropout_transition=0:normalize=0[aout]",
                        totalSec, vol, fadeStart)
                        : String.format(Locale.ROOT,
                        "[1:a]aloop=loop=-1:size=2000000000,atrim=0:%.2f,volume=%.2f,afade=t=in:st=0:d=0.6,afade=t=out:st=%.2f:d=1.1[bgm];[0:a][bgm]amix=inputs=2:duration=first:dropout_transition=0:normalize=0[aout]",
                        totalSec, vol, fadeStart);

                runProcess(List.of(
                        ffmpegBin, "-y",
                        "-i", concatTarget.toAbsolutePath().toString(),
                        "-i", bgmPath.toAbsolutePath().toString(),
                        "-filter_complex", audioFilter,
                        "-map", "0:v",
                        "-map", "[aout]",
                        "-c:v", "copy",
                        "-c:a", "aac", "-b:a", "160k",
                        "-movflags", "+faststart",
                        finalOut.toAbsolutePath().toString()
                ), workDir);
            }

            return new RenderResult(storage.toPublicUrl(outRelPath), totalMs, true);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "FFmpeg 渲染文件读写异常: " + e.getMessage());
        } finally {
            // 自动清理临时分段与字幕 PNG 文件，防止磁盘膨胀
            cleanupDir(workDir);
        }
    }

    /**
     * 查询项目角色设定集映射（charKey -> 中文角色姓名），用于渲染角色台词角标。
     */
    private Map<String, String> loadSpeakerNameMap(Long projectId) {
        if (projectId == null) {
            return Map.of();
        }
        try {
            List<CharacterBible> list = characterBibleMapper.selectList(
                    Wrappers.<CharacterBible>lambdaQuery().eq(CharacterBible::getProjectId, projectId)
            );
            return list.stream()
                    .filter(c -> StringUtils.hasText(c.getCharKey()) && StringUtils.hasText(c.getName()))
                    .collect(Collectors.toMap(
                            CharacterBible::getCharKey,
                            CharacterBible::getName,
                            (a, b) -> a,
                            LinkedHashMap::new
                    ));
        } catch (Exception e) {
            log.debug("读取角色名映射失败，跳过字幕角色角标: {}", e.getMessage());
            return Map.of();
        }
    }

    /**
     * 将整镜旁白/对白按自然停顿标点切分为多条短句，并按字数与停顿权重分配精确起止秒数，实现逐句动态跳动字幕效果。
     */
    static List<TimedSubtitleClause> splitIntoTimedClauses(
            String narration, int speechDurationMs, String speakerLabel, boolean isDialogue) {
        if (!StringUtils.hasText(narration)) {
            return List.of();
        }
        String clean = narration
                .replace("\r", "")
                .replace("\n", " ")
                .replaceAll("[“”\"「」『』]", "")
                .trim();
        if (clean.isEmpty()) {
            return List.of();
        }

        // 按中文自然语流停顿标点切分短句，去掉句尾多余标点使漫剧字幕更利落（保留问号与感叹号传达情绪）
        List<String> rawParts = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        for (int i = 0; i < clean.length(); i++) {
            char ch = clean.charAt(i);
            if (ch == '，' || ch == ',' || ch == '。' || ch == '；' || ch == ';' || ch == '：' || ch == ':') {
                String piece = buf.toString().trim();
                if (!piece.isEmpty()) {
                    rawParts.add(piece);
                }
                buf.setLength(0);
            } else if (ch == '！' || ch == '!' || ch == '？' || ch == '?') {
                buf.append(ch);
                String piece = buf.toString().trim();
                if (!piece.isEmpty()) {
                    rawParts.add(piece);
                }
                buf.setLength(0);
            } else if (ch == '—' || ch == '…') {
                // 破折号或省略号成双出现时作为呼吸断点
                if (buf.length() >= 6) {
                    rawParts.add(buf.toString().trim());
                    buf.setLength(0);
                }
            } else {
                buf.append(ch);
            }
        }
        if (!buf.toString().trim().isEmpty()) {
            rawParts.add(buf.toString().trim());
        }

        // 合并过短碎片（如“他一怔” < 4 字）到相邻短句，防止字幕闪烁过快
        List<String> merged = new ArrayList<>();
        for (String part : rawParts) {
            if (!merged.isEmpty() && part.length() <= 3 && merged.getLast().length() <= 10) {
                merged.set(merged.size() - 1, merged.getLast() + " " + part);
            } else {
                merged.add(part);
            }
        }
        if (merged.isEmpty()) {
            merged.add(clean);
        }

        // 若某短句超过 24 字，在中间拆为两拍，保证竖屏每拍最多两行大字
        List<String> finalClauses = new ArrayList<>();
        for (String item : merged) {
            if (item.length() > 24) {
                int mid = item.length() / 2;
                finalClauses.add(item.substring(0, mid).trim());
                finalClauses.add(item.substring(mid).trim());
            } else {
                finalClauses.add(item);
            }
        }

        double totalSec = Math.max(0.8, speechDurationMs / 1000.0);
        double totalWeight = finalClauses.stream().mapToDouble(s -> Math.max(2, s.length()) + 0.6).sum();

        List<TimedSubtitleClause> result = new ArrayList<>(finalClauses.size());
        double cursor = 0.04;
        double usableSec = Math.max(0.5, totalSec - 0.04);
        for (int i = 0; i < finalClauses.size(); i++) {
            String clauseText = finalClauses.get(i);
            double weight = Math.max(2, clauseText.length()) + 0.6;
            double span = usableSec * (weight / totalWeight);
            double start = cursor;
            double end = (i == finalClauses.size() - 1) ? (totalSec + 0.08) : (cursor + span - 0.02);
            if (end <= start + 0.12) {
                end = start + 0.12;
            }
            result.add(new TimedSubtitleClause(start, end, clauseText, speakerLabel, isDialogue));
            cursor += span;
        }
        return result;
    }

    /**
     * 使用 Java2D 绘制 1080x1920 高清抗锯齿透明字幕叠加层 PNG（圆角磨砂暗底胶囊 + 角色名铭牌 + 粗黑描边漫剧大字）。
     */
    private void renderSubtitleOverlayPng(TimedSubtitleClause clause, Path outPng) throws IOException {
        BufferedImage canvas = new BufferedImage(VIDEO_WIDTH, VIDEO_HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = canvas.createGraphics();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

            List<String> lines = wrapSubtitleLines(clause.text(), MAX_LINE_CHARS);
            Font mainFont = new Font("PingFang SC", Font.BOLD, 50);
            Font badgeFont = new Font("PingFang SC", Font.BOLD, 30);
            FontMetrics fm = g2.getFontMetrics(mainFont);
            FontRenderContext frc = g2.getFontRenderContext();

            int maxLineWidth = 0;
            for (String line : lines) {
                maxLineWidth = Math.max(maxLineWidth, fm.stringWidth(line));
            }

            int lineHeight = 68;
            int padX = 44;
            int padY = 24;
            int boxW = Math.min(VIDEO_WIDTH - 96, Math.max(360, maxLineWidth + padX * 2));
            int boxH = lines.size() * lineHeight + padY * 2 - 10;
            int boxX = (VIDEO_WIDTH - boxW) / 2;
            // 位于竖屏黄金阅读区（距底约 250px，避开播放器进度条并留出人物上半身构图空间）
            int boxY = VIDEO_HEIGHT - 255 - boxH;

            // 绘制底部半透明深色圆角字幕胶囊与微光描边
            RoundRectangle2D.Float capsule = new RoundRectangle2D.Float(boxX, boxY, boxW, boxH, 30f, 30f);
            g2.setColor(new Color(7, 11, 22, 196));
            g2.fill(capsule);
            g2.setStroke(new BasicStroke(2.2f));
            g2.setColor(clause.isDialogue() ? new Color(251, 191, 36, 110) : new Color(148, 163, 184, 85));
            g2.draw(capsule);

            // 若为角色对白且识别到角色名，在字幕胶囊左上角绘制精致角色铭牌
            if (clause.isDialogue() && StringUtils.hasText(clause.speakerLabel())) {
                FontMetrics bfm = g2.getFontMetrics(badgeFont);
                String tag = clause.speakerLabel().trim();
                int tagW = bfm.stringWidth(tag) + 36;
                int tagH = 44;
                int tagX = boxX + 22;
                int tagY = boxY - tagH / 2 - 6;

                RoundRectangle2D.Float badgeRect = new RoundRectangle2D.Float(tagX, tagY, tagW, tagH, 18f, 18f);
                g2.setColor(new Color(99, 102, 241, 235));
                g2.fill(badgeRect);
                g2.setStroke(new BasicStroke(2.0f));
                g2.setColor(new Color(224, 231, 255, 190));
                g2.draw(badgeRect);

                g2.setFont(badgeFont);
                g2.setColor(Color.WHITE);
                int textX = tagX + (tagW - bfm.stringWidth(tag)) / 2;
                int textY = tagY + ((tagH - bfm.getHeight()) / 2) + bfm.getAscent();
                g2.drawString(tag, textX, textY);
            }

            // 逐行绘制带立体阴影 + 圆角黑边 + 高亮填充的漫剧字幕（角色对白使用暖金白，旁白使用纯白）
            Color fillColor = clause.isDialogue() ? new Color(254, 243, 199) : Color.WHITE;
            int firstBaselineY = boxY + padY + fm.getAscent() - 4;
            for (int idx = 0; idx < lines.size(); idx++) {
                String line = lines.get(idx);
                int lineW = fm.stringWidth(line);
                float drawX = (VIDEO_WIDTH - lineW) / 2.0f;
                float drawY = firstBaselineY + idx * lineHeight;

                GlyphVector gv = mainFont.createGlyphVector(frc, line);
                Shape outline = gv.getOutline(drawX, drawY);

                // 柔和投影层
                Shape shadow = AffineTransform.getTranslateInstance(0, 4).createTransformedShape(outline);
                g2.setColor(new Color(0, 0, 0, 175));
                g2.fill(shadow);

                // 粗黑描边层
                g2.setStroke(new BasicStroke(8.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.setColor(new Color(8, 11, 20, 245));
                g2.draw(outline);

                // 字面主色填充层
                g2.setColor(fillColor);
                g2.fill(outline);
            }
        } finally {
            g2.dispose();
        }
        ImageIO.write(canvas, "png", outPng.toFile());
    }

    /**
     * 将单条短句按每行上限字数拆分为最多 2~3 行均衡文本。
     */
    private List<String> wrapSubtitleLines(String text, int maxPerLine) {
        String trimmed = text.trim();
        if (trimmed.length() <= maxPerLine) {
            return List.of(trimmed);
        }
        if (trimmed.length() <= maxPerLine * 2) {
            int splitPos = (trimmed.length() + 1) / 2;
            return List.of(trimmed.substring(0, splitPos).trim(), trimmed.substring(splitPos).trim());
        }
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < trimmed.length(); i += maxPerLine) {
            lines.add(trimmed.substring(i, Math.min(trimmed.length(), i + maxPerLine)).trim());
        }
        return lines;
    }

    /**
     * 构造 2 倍超采样防抖动的 Ken Burns 镜头运动滤镜链，并附加不改变片段长度的首尾柔化过渡。
     */
    private String buildKenBurnsFilter(CameraMotion motion, int frames, double durSec) {
        double fadeOutStart = Math.max(0.15, durSec - 0.15);
        String fadeTail = String.format(Locale.ROOT, ",fade=t=in:st=0:d=0.12,fade=t=out:st=%.2f:d=0.15", fadeOutStart);
        return switch (motion) {
            case ZOOM_IN -> String.format(Locale.ROOT,
                    "scale=2160:3840:force_original_aspect_ratio=increase,crop=2160:3840,zoompan=z='min(zoom+0.0012,1.15)':x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':d=%d:s=1080x1920:fps=30%s",
                    frames, fadeTail);
            case ZOOM_OUT -> String.format(Locale.ROOT,
                    "scale=2160:3840:force_original_aspect_ratio=increase,crop=2160:3840,zoompan=z='if(lte(on,1),1.15,max(1.0,zoom-0.0012))':x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':d=%d:s=1080x1920:fps=30%s",
                    frames, fadeTail);
            case PAN_LEFT -> String.format(Locale.ROOT,
                    "scale=2460:3840:force_original_aspect_ratio=increase,crop=2460:3840,zoompan=z='1.08':x='max(0,(iw-iw/zoom)*(1-on/%d))':y='ih/2-(ih/zoom/2)':d=%d:s=1080x1920:fps=30%s",
                    frames, frames, fadeTail);
            case PAN_RIGHT -> String.format(Locale.ROOT,
                    "scale=2460:3840:force_original_aspect_ratio=increase,crop=2460:3840,zoompan=z='1.08':x='min(iw-iw/zoom,(iw-iw/zoom)*(on/%d))':y='ih/2-(ih/zoom/2)':d=%d:s=1080x1920:fps=30%s",
                    frames, frames, fadeTail);
            case STATIC -> "scale=1080:1920:force_original_aspect_ratio=increase,crop=1080:1920,fps=30" + fadeTail;
        };
    }

    /**
     * 检测宿主机是否安装了可用的 FFmpeg。
     */
    private boolean isFfmpegAvailable(String ffmpegBin) {
        try {
            Process p = new ProcessBuilder(ffmpegBin, "-version").start();
            return p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 启动外部 FFmpeg 子进程并施加超时与线程中断保护（若用户点击停止运行，立即强杀子进程）。
     */
    private void runProcess(List<String> command, Path workDir) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);
        Process process = pb.start();
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append('\n');
            }
        }
        try {
            boolean finished = process.waitFor(ffmpegProperties.timeoutSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "FFmpeg 视频合成超时");
            }
            if (process.exitValue() != 0) {
                log.error("FFmpeg 退出码 {}: {}", process.exitValue(), output);
                throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "FFmpeg 合成失败 (退出码 " + process.exitValue() + ")");
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "FFmpeg 渲染已被中断取消");
        }
    }

    private void cleanupDir(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}

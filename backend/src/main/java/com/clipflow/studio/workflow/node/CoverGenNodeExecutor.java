package com.clipflow.studio.workflow.node;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.ai.AiGateway;
import com.clipflow.studio.ai.LocalAssetStorage;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.mapper.SceneAssetMapper;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.SceneAsset;
import com.clipflow.studio.model.enums.NodeType;
import com.clipflow.studio.workflow.FingerprintUtils;
import com.clipflow.studio.workflow.NodeExecutionContext;
import com.clipflow.studio.workflow.NodeExecutionContext.NodeExecutionOutcome;
import com.clipflow.studio.workflow.NodeExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.AffineTransform;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 9:16 竖屏爆款海报封面合成与短视频标题话题生成节点执行器（COVER_GEN）：
 * 可作为独立分支挂接在生图节点之后，自动挑选最具戏剧张力的分镜原画，
 * 调用大模型提炼吸睛主副标题与发布话题文案，并使用 Java2D 渲染带鎏金立体描边大字的 1080x1920 竖版封面海报。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CoverGenNodeExecutor implements NodeExecutor {

    private final SceneAssetMapper sceneAssetMapper;
    private final LocalAssetStorage storage;
    private final AiGateway aiGateway;
    private final ObjectMapper objectMapper;

    /** 大模型封面标题与发布文案结构契约 */
    public record CoverCopySchema(
            String mainTitle,
            String subTitle,
            String publishCopy
    ) {}

    @Override
    public NodeType supportedType() {
        return NodeType.COVER_GEN;
    }

    @Override
    public String computeDataFingerprint(Project project, GraphNode node) {
        List<SceneAsset> scenes = listReadyScenes(project.getId());
        if (scenes.isEmpty()) {
            return "empty";
        }
        SceneAsset hero = pickHeroScene(scenes, node);
        String customTitle = readStringConfig(node, "coverTitle", "");
        String badge = readStringConfig(node, "badgeText", "热播漫剧");
        return FingerprintUtils.sha256Short(hero.getId() + ":" + hero.getImageUrl() + ":" + customTitle + ":" + badge + ":" + project.getTitle());
    }

    @Override
    public boolean hasMaterializedOutput(Project project) {
        Path latestCover = storage.resolvePath("projects/" + project.getId() + "/covers/latest_cover.png");
        return latestCover != null && Files.isRegularFile(latestCover);
    }

    @Override
    public NodeExecutionOutcome execute(NodeExecutionContext context) {
        context.checkCancelled();
        Project project = context.project();
        List<SceneAsset> scenes = listReadyScenes(project.getId());
        if (scenes.isEmpty()) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "尚未生成分镜画面，请先运行首帧生图节点后再生成封面");
        }

        SceneAsset heroScene = pickHeroScene(scenes, context.node());
        Path heroImgPath = storage.resolveFromPublicUrl(heroScene.getImageUrl());
        if (heroImgPath == null || !Files.isRegularFile(heroImgPath)) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "所选封面底图文件不存在");
        }

        String customTitle = readStringConfig(context.node(), "coverTitle", "");
        String badgeText = readStringConfig(context.node(), "badgeText", "高能漫剧");

        CoverCopySchema copy = generateCoverCopy(project, heroScene, customTitle, context);
        byte[] posterPng = renderVerticalPosterPng(heroImgPath, badgeText, copy.mainTitle(), copy.subTitle());

        // 固定写入 latest_cover.png 供缓存检测，同时写入带时间戳公开 URL 避免浏览器旧图缓存
        storage.saveBytes("projects/" + project.getId() + "/covers/latest_cover.png", posterPng);
        String stampedRel = "projects/" + project.getId() + "/covers/cover_" + System.currentTimeMillis() + ".png";
        String coverUrl = storage.saveBytes(stampedRel, posterPng);

        return new NodeExecutionOutcome(
                "已生成 9:16 竖屏封面：《" + copy.mainTitle() + "》",
                Map.of(
                        "coverUrl", coverUrl,
                        "mainTitle", copy.mainTitle(),
                        "subTitle", copy.subTitle(),
                        "publishCopy", copy.publishCopy(),
                        "heroSceneSeq", heroScene.getSeq()
                ),
                null
        );
    }

    private CoverCopySchema generateCoverCopy(
            Project project,
            SceneAsset heroScene,
            String customTitle,
            NodeExecutionContext ctx
    ) {
        String rawTitle = project.getTitle() == null ? "奇幻漫剧" : project.getTitle().replace("示例漫剧：", "").trim();
        String fallbackMain = StringUtils.hasText(customTitle)
                ? customTitle.trim()
                : (rawTitle.length() > 8 ? rawTitle.substring(0, 8) : rawTitle);
        String fallbackSub = heroScene.getNarration() != null && heroScene.getNarration().length() > 14
                ? heroScene.getNarration().substring(0, 14) + "！"
                : "雨夜破庙，禁术觉醒逆天改命！";
        String fallbackPost = "🔥 " + rawTitle + "｜" + fallbackSub + " #AI漫剧 #小说推文 #国漫热血 #一口气看完";

        if (StringUtils.hasText(customTitle) || aiGateway.isMockLlm()) {
            return new CoverCopySchema(fallbackMain, fallbackSub, fallbackPost);
        }

        try {
            String sys = """
                    你是短视频爆款漫剧运营总监。请根据剧名与高能分镜台词，输出纯 JSON：
                    {"mainTitle":"不超过7个字的极具冲击力封面主标题","subTitle":"不超过14个字的悬念副标题","publishCopy":"带4个热门#话题标签的抖音发布文案"}
                    """;
            String usr = "剧名：" + rawTitle + "\n高能分镜台词：" + heroScene.getNarration();
            AiGateway.LlmCallResult res = aiGateway.chatJson(sys, usr, null);
            ctx.totalTokens().addAndGet(res.estimatedTokens());
            CoverCopySchema out = objectMapper.readValue(res.content(), CoverCopySchema.class);
            return new CoverCopySchema(
                    StringUtils.hasText(out.mainTitle()) ? trimLen(out.mainTitle(), 8) : fallbackMain,
                    StringUtils.hasText(out.subTitle()) ? trimLen(out.subTitle(), 15) : fallbackSub,
                    StringUtils.hasText(out.publishCopy()) ? out.publishCopy() : fallbackPost
            );
        } catch (Exception ex) {
            log.debug("LLM 生成封面文案降级使用默认提取标题: {}", ex.getMessage());
            return new CoverCopySchema(fallbackMain, fallbackSub, fallbackPost);
        }
    }

    /**
     * 使用 Java2D 将分镜原画合成为 1080x1920 电影级暗角 + 左上角热播角标 + 鎏金渐变粗描边大字竖屏封面海报。
     */
    private byte[] renderVerticalPosterPng(Path bgImgPath, String badgeText, String mainTitle, String subTitle) {
        int W = 1080;
        int H = 1920;
        try {
            BufferedImage src = ImageIO.read(bgImgPath.toFile());
            BufferedImage poster = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
            Graphics2D g2 = poster.createGraphics();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

                // 1. 居中裁切铺满 1080x1920 底图
                if (src != null) {
                    double scale = Math.max((double) W / src.getWidth(), (double) H / src.getHeight());
                    int dw = (int) Math.round(src.getWidth() * scale);
                    int dh = (int) Math.round(src.getHeight() * scale);
                    g2.drawImage(src, (W - dw) / 2, (H - dh) / 2, dw, dh, null);
                }

                // 2. 顶部与底部电影感渐变暗角遮罩，突出封面大字可读性
                g2.setPaint(new GradientPaint(0, 0, new Color(5, 8, 18, 175), 0, 320, new Color(5, 8, 18, 0)));
                g2.fillRect(0, 0, W, 320);
                g2.setPaint(new GradientPaint(0, H - 720, new Color(5, 8, 18, 0), 0, H, new Color(4, 6, 15, 238)));
                g2.fillRect(0, H - 720, W, 720);

                FontRenderContext frc = g2.getFontRenderContext();

                // 3. 左上角热播角标胶囊
                if (StringUtils.hasText(badgeText)) {
                    Font badgeFont = new Font("PingFang SC", Font.BOLD, 34);
                    FontMetrics bfm = g2.getFontMetrics(badgeFont);
                    int bw = bfm.stringWidth(badgeText) + 56;
                    int bh = 62;
                    RoundRectangle2D.Float pill = new RoundRectangle2D.Float(58, 68, bw, bh, 31, 31);
                    g2.setPaint(new GradientPaint(58, 68, new Color(244, 63, 94), 58 + bw, 68 + bh, new Color(99, 102, 241)));
                    g2.fill(pill);
                    g2.setStroke(new BasicStroke(2.5f));
                    g2.setColor(new Color(255, 255, 255, 190));
                    g2.draw(pill);

                    g2.setFont(badgeFont);
                    g2.setColor(Color.WHITE);
                    g2.drawString(badgeText, 58 + 28, 68 + ((bh - bfm.getHeight()) / 2) + bfm.getAscent());
                }

                // 4. 底部黄金视觉区：鎏金渐变超粗描边主标题
                Font titleFont = new Font("PingFang SC", Font.BOLD, 108);
                FontMetrics tfm = g2.getFontMetrics(titleFont);
                int titleW = tfm.stringWidth(mainTitle);
                float titleX = Math.max(48f, (W - titleW) / 2.0f);
                float titleY = H - 290f;

                GlyphVector tgv = titleFont.createGlyphVector(frc, mainTitle);
                Shape titleShape = tgv.getOutline(titleX, titleY);

                Shape dropShadow = AffineTransform.getTranslateInstance(0, 10).createTransformedShape(titleShape);
                g2.setColor(new Color(0, 0, 0, 210));
                g2.fill(dropShadow);

                g2.setStroke(new BasicStroke(18f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.setColor(new Color(10, 12, 24, 250));
                g2.draw(titleShape);

                g2.setPaint(new GradientPaint(0, titleY - 90, new Color(255, 251, 235), 0, titleY + 15, new Color(251, 191, 36)));
                g2.fill(titleShape);

                // 5. 悬念副标题胶囊条
                if (StringUtils.hasText(subTitle)) {
                    Font subFont = new Font("PingFang SC", Font.BOLD, 44);
                    FontMetrics sfm = g2.getFontMetrics(subFont);
                    int sw = Math.min(W - 96, sfm.stringWidth(subTitle) + 72);
                    int sh = 76;
                    int sx = (W - sw) / 2;
                    int sy = H - 210;

                    RoundRectangle2D.Float subBox = new RoundRectangle2D.Float(sx, sy, sw, sh, 22, 22);
                    g2.setColor(new Color(15, 23, 42, 215));
                    g2.fill(subBox);
                    g2.setStroke(new BasicStroke(2.2f));
                    g2.setColor(new Color(251, 191, 36, 155));
                    g2.draw(subBox);

                    g2.setFont(subFont);
                    g2.setColor(new Color(248, 250, 252));
                    int textX = (W - sfm.stringWidth(subTitle)) / 2;
                    g2.drawString(subTitle, textX, sy + ((sh - sfm.getHeight()) / 2) + sfm.getAscent());
                }
            } finally {
                g2.dispose();
            }

            try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
                ImageIO.write(poster, "png", baos);
                return baos.toByteArray();
            }
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "合成竖屏封面图失败: " + ex.getMessage());
        }
    }

    private SceneAsset pickHeroScene(List<SceneAsset> scenes, GraphNode node) {
        int preferredSeq = 0;
        if (node != null && node.data() != null && node.data().config() != null) {
            Object v = node.data().config().get("heroSceneSeq");
            if (v instanceof Number n) {
                preferredSeq = n.intValue();
            }
        }
        if (preferredSeq > 0) {
            for (SceneAsset s : scenes) {
                if (s.getSeq() != null && s.getSeq() == preferredSeq) {
                    return s;
                }
            }
        }
        // 默认优先选取主角对白特写镜（第 2 镜或情绪最强烈的一镜）
        return scenes.stream()
                .filter(s -> !"narrator".equalsIgnoreCase(s.getSpeakerKey()))
                .findFirst()
                .orElse(scenes.getFirst());
    }

    private List<SceneAsset> listReadyScenes(Long projectId) {
        return sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, projectId)
                        .isNotNull(SceneAsset::getImageUrl)
                        .orderByAsc(SceneAsset::getSeq)
        );
    }

    private String readStringConfig(GraphNode node, String key, String defaultVal) {
        if (node != null && node.data() != null && node.data().config() != null) {
            Object v = node.data().config().get(key);
            if (v instanceof String s && StringUtils.hasText(s)) {
                return s.trim();
            }
        }
        return defaultVal;
    }

    private String trimLen(String s, int max) {
        String clean = s.trim();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }
}

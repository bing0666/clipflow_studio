package com.clipflow.studio.config;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.ai.AiGateway;
import com.clipflow.studio.ai.AiGateway.TtsGenResult;
import com.clipflow.studio.ai.LocalAssetStorage;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.mapper.CharacterBibleMapper;
import com.clipflow.studio.model.entity.CharacterBible;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 全局角色与旁白资产管理服务：
 * 1. 统一维护跨项目可复用的「旁白音色资产（NARRATOR）」与「角色形象资产（CHARACTER）」；
 * 2. 支持角色三视图参考图（正面立绘 frontImageUrl、左侧视图 leftImageUrl、右侧视图 rightImageUrl）AI 生成与独立上传；
 * 3. 支持角色与旁白专属配音试听生成（sampleAudioUrl）与本地参考音频上传，在资产管理与工作流节点内直接播放。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssetLibraryService {

    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of("image/png", "image/jpeg", "image/webp");
    private static final Set<String> ALLOWED_AUDIO_EXTS = Set.of(".mp3", ".wav", ".m4a", ".ogg", ".aac");

    private final LocalAssetStorage storage;
    private final ObjectMapper objectMapper;
    private final CharacterBibleMapper characterBibleMapper;
    private final AiGateway aiGateway;

    private volatile List<StudioAsset> cache = List.of();

    /**
     * 单个可复用资产定义（旁白或角色，含角色三视图与配音试听音频）。
     */
    public record StudioAsset(
            String assetKey,
            String assetType,
            String name,
            List<String> aliases,
            String appearance,
            String styleNote,
            String voiceId,
            double speechRate,
            String avatarUrl,
            String frontImageUrl,
            String leftImageUrl,
            String rightImageUrl,
            String sampleAudioUrl,
            String sampleText
    ) {}

    /**
     * 资产配音试听请求参数。
     */
    public record VoicePreviewRequest(
            String assetKey,
            String assetType,
            String name,
            String voiceId,
            Double speechRate,
            String sampleText
    ) {}

    /**
     * 资产配音试听响应结果。
     */
    public record VoicePreviewResponse(
            String audioUrl,
            int durationMs,
            String sampleText,
            List<StudioAsset> assets
    ) {}

    @PostConstruct
    public void init() {
        Path file = resolveStoreFile();
        List<StudioAsset> initial = null;
        if (Files.isRegularFile(file)) {
            try {
                String json = Files.readString(file, StandardCharsets.UTF_8);
                List<StudioAsset> loaded = objectMapper.readValue(json, new TypeReference<>() {});
                if (loaded != null && !loaded.isEmpty()) {
                    initial = loaded.stream().map(this::normalizeExistingAsset).toList();
                }
            } catch (Exception ex) {
                log.warn("加载资产库文件失败，将重建默认资产库: {}", ex.getMessage());
            }
        }
        if (initial == null || initial.isEmpty()) {
            initial = buildDefaultAssets().stream().map(this::normalizeExistingAsset).toList();
        }
        this.cache = initial;
        persist(this.cache);

        // 后台异步为尚未生成试听音频的内置角色/旁白预合成免费中文试听语音，打开资产管理即可直接点击播放
        Thread.ofVirtual().name("asset-audio-prewarm").start(this::prewarmMissingSampleAudios);
    }

    /** 查询全部旁白与角色资产 */
    public List<StudioAsset> listAll() {
        if (cache == null || cache.isEmpty()) {
            cache = buildDefaultAssets().stream().map(this::normalizeExistingAsset).toList();
        }
        return cache;
    }

    /** 按 assetKey 查找单个资产 */
    public StudioAsset findByKey(String assetKey) {
        if (!StringUtils.hasText(assetKey)) {
            return null;
        }
        return listAll().stream()
                .filter(a -> Objects.equals(a.assetKey(), assetKey.trim()))
                .findFirst()
                .orElse(null);
    }

    /** 获取默认旁白资产（兜底返回首个 NARRATOR 资产） */
    public StudioAsset getDefaultNarrator() {
        return listAll().stream()
                .filter(a -> "NARRATOR".equalsIgnoreCase(a.assetType()))
                .findFirst()
                .orElse(new StudioAsset(
                        "narrator_yunxi", "NARRATOR", "沉稳男声旁白",
                        List.of(), "", "适合故事解说与漫剧旁白",
                        "zh-CN-YunxiNeural", 1.15, "", "", "", "", "",
                        "夜色笼罩荒山古庙，一场关乎命运的对决即将拉开序幕。"
                ));
    }

    /** 根据文本内容自动匹配资产库中已有的角色（仅用于新建未配置项目时的智能初选） */
    public List<StudioAsset> matchCharactersInText(String text) {
        if (!StringUtils.hasText(text)) {
            return List.of();
        }
        List<StudioAsset> matched = new ArrayList<>();
        for (StudioAsset asset : listAll()) {
            if (!"CHARACTER".equalsIgnoreCase(asset.assetType())) {
                continue;
            }
            if (StringUtils.hasText(asset.name()) && text.contains(asset.name().trim())) {
                matched.add(asset);
                continue;
            }
            if (asset.aliases() != null) {
                for (String alias : asset.aliases()) {
                    if (StringUtils.hasText(alias) && text.contains(alias.trim())) {
                        matched.add(asset);
                        break;
                    }
                }
            }
        }
        return matched;
    }

    /** 新增或保存修改单个旁白/角色资产，并同步刷新已引用该资产的项目设定 */
    public synchronized List<StudioAsset> upsertAsset(StudioAsset incoming) {
        if (incoming == null || !StringUtils.hasText(incoming.name())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "资产名称不能为空");
        }
        String type = "NARRATOR".equalsIgnoreCase(incoming.assetType()) ? "NARRATOR" : "CHARACTER";
        String key = StringUtils.hasText(incoming.assetKey())
                ? incoming.assetKey().trim()
                : (("NARRATOR".equals(type) ? "narrator_" : "char_") + (System.currentTimeMillis() % 1000000));

        StudioAsset prev = findByKey(key);
        List<String> cleanAliases = "NARRATOR".equals(type) || incoming.aliases() == null
                ? List.of()
                : incoming.aliases().stream().filter(StringUtils::hasText).map(String::trim).distinct().toList();

        String front = "NARRATOR".equals(type) ? "" : firstNonBlank(incoming.frontImageUrl(), prev != null ? prev.frontImageUrl() : "");
        String left = "NARRATOR".equals(type) ? "" : firstNonBlank(incoming.leftImageUrl(), prev != null ? prev.leftImageUrl() : "");
        String right = "NARRATOR".equals(type) ? "" : firstNonBlank(incoming.rightImageUrl(), prev != null ? prev.rightImageUrl() : "");
        String avatar = firstNonBlank(incoming.avatarUrl(), front, prev != null ? prev.avatarUrl() : "");
        if ("CHARACTER".equals(type) && !StringUtils.hasText(front) && StringUtils.hasText(avatar)) {
            front = avatar;
        }

        String voice = StringUtils.hasText(incoming.voiceId()) ? incoming.voiceId().trim() : "zh-CN-YunxiNeural";
        double rate = incoming.speechRate() > 0.5 ? incoming.speechRate() : 1.15;
        String sampleText = firstNonBlank(
                incoming.sampleText(),
                prev != null ? prev.sampleText() : "",
                defaultSampleText(type, incoming.name().trim())
        );

        // 若音色或语速发生变化，清空旧试听缓存以便重新试听最新音色；若未变则保留试听音频
        boolean voiceChanged = prev != null && (!Objects.equals(prev.voiceId(), voice)
                || Math.abs(prev.speechRate() - rate) > 0.01);
        String sampleAudio = voiceChanged
                ? safeTrim(incoming.sampleAudioUrl())
                : firstNonBlank(incoming.sampleAudioUrl(), prev != null ? prev.sampleAudioUrl() : "");

        StudioAsset normalized = new StudioAsset(
                key,
                type,
                incoming.name().trim(),
                cleanAliases,
                "NARRATOR".equals(type) ? "" : safeTrim(incoming.appearance()),
                safeTrim(incoming.styleNote()),
                voice,
                rate,
                avatar,
                front,
                left,
                right,
                sampleAudio,
                sampleText
        );

        Map<String, StudioAsset> map = new LinkedHashMap<>();
        for (StudioAsset existing : listAll()) {
            map.put(existing.assetKey(), existing);
        }
        map.put(normalized.assetKey(), normalized);

        List<StudioAsset> updated = new ArrayList<>(map.values());
        this.cache = updated;
        persist(updated);
        propagateToActiveProjectBibles(normalized);
        return updated;
    }

    /** 删除指定资产（至少保留 1 个旁白资产） */
    public synchronized List<StudioAsset> deleteAsset(String assetKey) {
        List<StudioAsset> current = listAll();
        StudioAsset target = findByKey(assetKey);
        if (target == null) {
            return current;
        }
        if ("NARRATOR".equalsIgnoreCase(target.assetType())) {
            long narratorCount = current.stream().filter(a -> "NARRATOR".equalsIgnoreCase(a.assetType())).count();
            if (narratorCount <= 1) {
                throw new BusinessException(ErrorCode.PARAMS_ERROR, "至少需要保留一个旁白音色资产");
            }
        }
        List<StudioAsset> remaining = current.stream()
                .filter(a -> !Objects.equals(a.assetKey(), assetKey))
                .toList();
        this.cache = remaining;
        persist(remaining);
        return remaining;
    }

    /**
     * 上传角色指定视角参考图（front 正面立绘 / left 左侧视图 / right 右侧视图）。
     */
    public synchronized List<StudioAsset> uploadViewImage(String assetKey, String view, MultipartFile file) {
        StudioAsset target = findByKey(assetKey);
        if (target == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "未找到该资产");
        }
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "上传图片不能为空");
        }
        String ct = file.getContentType();
        if (ct == null || !ALLOWED_IMAGE_TYPES.contains(ct.toLowerCase())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "仅支持 PNG / JPG / WEBP 图片");
        }
        String normalizedView = normalizeViewSlot(view);
        String ext = ct.contains("png") ? ".png" : (ct.contains("webp") ? ".webp" : ".jpg");
        String relPath = "library/views/" + assetKey + "_" + normalizedView + "_" + System.currentTimeMillis() + ext;
        try {
            String url = storage.saveBytes(relPath, file.getBytes());
            String avatar = target.avatarUrl();
            String front = target.frontImageUrl();
            String left = target.leftImageUrl();
            String right = target.rightImageUrl();
            switch (normalizedView) {
                case "left" -> left = url;
                case "right" -> right = url;
                default -> {
                    front = url;
                    avatar = url;
                }
            }
            if (!StringUtils.hasText(avatar)) {
                avatar = url;
            }
            return replaceSingleAsset(new StudioAsset(
                    target.assetKey(), target.assetType(), target.name(), target.aliases(),
                    target.appearance(), target.styleNote(), target.voiceId(), target.speechRate(),
                    avatar, front, left, right, target.sampleAudioUrl(), target.sampleText()
            ));
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "保存角色视角图片失败: " + e.getMessage());
        }
    }

    /**
     * AI 自动生成角色三视图（all 一次生成正/左/右一致三视图并自动裁切，或单视角 front/left/right 独立重绘）。
     */
    public List<StudioAsset> generateCharacterViews(String assetKey, String view) {
        StudioAsset target = findByKey(assetKey);
        if (target == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "未找到该角色资产，请先保存资产");
        }
        if (!"CHARACTER".equalsIgnoreCase(target.assetType())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "旁白资产无需生成角色立绘");
        }
        String desc = StringUtils.hasText(target.appearance())
                ? target.appearance().trim()
                : (target.name() + "，精致动漫人物形象，服饰细节清晰");
        String slot = (view == null ? "all" : view.trim().toLowerCase());
        long ts = System.currentTimeMillis();

        if ("all".equals(slot)) {
            String sheetPrompt = "动漫角色设定三视图，同一人物从左到右等距并排展示三个全身视角："
                    + "最左侧为正面全身站立视图，中间为左侧面90度全身站立视图，最右侧为右侧面90度全身站立视图；"
                    + "纯深蓝灰干净背景，无任何文字标签与水印，三个视角的人物五官发型与服装完全一致。人物特征：" + desc;
            byte[] rawBytes = aiGateway.generateRawImageBytes(sheetPrompt, true);
            String[] urls = sliceThreeViewSheet(assetKey, rawBytes, ts);
            synchronized (this) {
                StudioAsset latest = findByKey(assetKey);
                if (latest == null) {
                    return listAll();
                }
                return replaceSingleAsset(new StudioAsset(
                        latest.assetKey(), latest.assetType(), latest.name(), latest.aliases(),
                        latest.appearance(), latest.styleNote(), latest.voiceId(), latest.speechRate(),
                        urls[0], urls[0], urls[1], urls[2], latest.sampleAudioUrl(), latest.sampleText()
                ));
            }
        }

        String normalizedSlot = normalizeViewSlot(slot);
        String anglePrompt = switch (normalizedSlot) {
            case "left" -> "动漫角色设定图，单人左侧面90度全身站立视图（面朝画面左侧），纯深色干净背景，无文字水印，高清二次元立绘。人物特征：" + desc;
            case "right" -> "动漫角色设定图，单人右侧面90度全身站立视图（面朝画面右侧），纯深色干净背景，无文字水印，高清二次元立绘。人物特征：" + desc;
            default -> "动漫角色设定图，单人正面全身站立立绘（面朝正前方），纯深色干净背景，无文字水印，高清二次元立绘。人物特征：" + desc;
        };
        byte[] singleBytes = aiGateway.generateRawImageBytes(anglePrompt, false);
        String url = storage.saveBytes("library/views/" + assetKey + "_" + normalizedSlot + "_" + ts + ".png", singleBytes);

        synchronized (this) {
            StudioAsset latest = findByKey(assetKey);
            if (latest == null) {
                return listAll();
            }
            String avatar = latest.avatarUrl();
            String front = latest.frontImageUrl();
            String left = latest.leftImageUrl();
            String right = latest.rightImageUrl();
            switch (normalizedSlot) {
                case "left" -> left = url;
                case "right" -> right = url;
                default -> {
                    front = url;
                    avatar = url;
                }
            }
            if (!StringUtils.hasText(avatar)) {
                avatar = url;
            }
            return replaceSingleAsset(new StudioAsset(
                    latest.assetKey(), latest.assetType(), latest.name(), latest.aliases(),
                    latest.appearance(), latest.styleNote(), latest.voiceId(), latest.speechRate(),
                    avatar, front, left, right, latest.sampleAudioUrl(), latest.sampleText()
            ));
        }
    }

    /**
     * 合成角色或旁白的试听配音，并自动回写到该资产的 sampleAudioUrl 以便随时直接播放。
     */
    public VoicePreviewResponse previewVoiceAudio(VoicePreviewRequest req) {
        if (req == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "试听参数不能为空");
        }
        String type = "NARRATOR".equalsIgnoreCase(req.assetType()) ? "NARRATOR" : "CHARACTER";
        String name = StringUtils.hasText(req.name()) ? req.name().trim() : ("NARRATOR".equals(type) ? "旁白" : "角色");
        String voiceId = StringUtils.hasText(req.voiceId()) ? req.voiceId().trim() : "zh-CN-YunxiNeural";
        double rate = (req.speechRate() != null && req.speechRate() > 0.5) ? req.speechRate() : 1.15;
        String text = StringUtils.hasText(req.sampleText()) ? req.sampleText().trim() : defaultSampleText(type, name);
        String tag = StringUtils.hasText(req.assetKey()) ? req.assetKey().trim() : "draft";

        TtsGenResult result = aiGateway.generateAssetVoicePreview(tag, text, voiceId, rate);
        List<StudioAsset> latestList = listAll();

        if (StringUtils.hasText(req.assetKey())) {
            synchronized (this) {
                StudioAsset existing = findByKey(req.assetKey());
                if (existing != null) {
                    latestList = replaceSingleAsset(new StudioAsset(
                            existing.assetKey(), existing.assetType(), existing.name(), existing.aliases(),
                            existing.appearance(), existing.styleNote(), voiceId, rate,
                            existing.avatarUrl(), existing.frontImageUrl(), existing.leftImageUrl(), existing.rightImageUrl(),
                            result.audioUrl(), text
                    ));
                }
            }
        }
        return new VoicePreviewResponse(result.audioUrl(), result.durationMs(), text, latestList);
    }

    /**
     * 上传本地参考配音音频（支持 MP3 / WAV / M4A / OGG）。
     */
    public synchronized List<StudioAsset> uploadSampleAudio(String assetKey, MultipartFile file) {
        StudioAsset target = findByKey(assetKey);
        if (target == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "未找到该资产");
        }
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "上传音频文件不能为空");
        }
        String origName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        String ext = ".mp3";
        for (String candidate : ALLOWED_AUDIO_EXTS) {
            if (origName.endsWith(candidate)) {
                ext = candidate;
                break;
            }
        }
        String relPath = "library/audio/" + assetKey + "_upload_" + System.currentTimeMillis() + ext;
        try {
            String url = storage.saveBytes(relPath, file.getBytes());
            return replaceSingleAsset(new StudioAsset(
                    target.assetKey(), target.assetType(), target.name(), target.aliases(),
                    target.appearance(), target.styleNote(), target.voiceId(), target.speechRate(),
                    target.avatarUrl(), target.frontImageUrl(), target.leftImageUrl(), target.rightImageUrl(),
                    url, target.sampleText()
            ));
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "保存音频文件失败: " + e.getMessage());
        }
    }

    /**
     * 将一张横版三视图设定集图片等分为正面、左侧、右侧三张独立立绘 PNG 保存。
     */
    public String[] sliceThreeViewSheet(String assetKey, byte[] rawImageBytes, long ts) {
        try {
            BufferedImage sheet = ImageIO.read(new ByteArrayInputStream(rawImageBytes));
            if (sheet == null || sheet.getWidth() < 90 || sheet.getHeight() < 90) {
                String fallbackUrl = storage.saveBytes("library/views/" + assetKey + "_front_" + ts + ".png", rawImageBytes);
                return new String[]{fallbackUrl, fallbackUrl, fallbackUrl};
            }
            int partW = sheet.getWidth() / 3;
            int h = sheet.getHeight();
            String[] slots = {"front", "left", "right"};
            String[] urls = new String[3];
            for (int i = 0; i < 3; i++) {
                int x = i * partW;
                int w = (i == 2) ? (sheet.getWidth() - x) : partW;
                BufferedImage sub = sheet.getSubimage(x, 0, w, h);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(sub, "png", out);
                String suffix = ts > 0 ? ("_" + ts) : "";
                urls[i] = storage.saveBytes("library/views/" + assetKey + "_" + slots[i] + suffix + ".png", out.toByteArray());
            }
            return urls;
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "裁切角色三视图失败: " + e.getMessage());
        }
    }

    private synchronized List<StudioAsset> replaceSingleAsset(StudioAsset updatedAsset) {
        Map<String, StudioAsset> map = new LinkedHashMap<>();
        for (StudioAsset item : listAll()) {
            map.put(item.assetKey(), item);
        }
        map.put(updatedAsset.assetKey(), updatedAsset);
        List<StudioAsset> next = new ArrayList<>(map.values());
        this.cache = next;
        persist(next);
        propagateToActiveProjectBibles(updatedAsset);
        return next;
    }

    private StudioAsset normalizeExistingAsset(StudioAsset raw) {
        String type = "NARRATOR".equalsIgnoreCase(raw.assetType()) ? "NARRATOR" : "CHARACTER";
        String key = safeTrim(raw.assetKey());
        String front = "NARRATOR".equals(type) ? "" : safeTrim(raw.frontImageUrl());
        String left = "NARRATOR".equals(type) ? "" : safeTrim(raw.leftImageUrl());
        String right = "NARRATOR".equals(type) ? "" : safeTrim(raw.rightImageUrl());
        String avatar = safeTrim(raw.avatarUrl());

        // 自动关联本地已预置的角色三视图文件（如 library/views/char_linfeng_front.png）
        if ("CHARACTER".equals(type) && StringUtils.hasText(key)) {
            if (!StringUtils.hasText(front) && Files.isRegularFile(storage.resolvePath("library/views/" + key + "_front.png"))) {
                front = storage.toPublicUrl("library/views/" + key + "_front.png");
            }
            if (!StringUtils.hasText(left) && Files.isRegularFile(storage.resolvePath("library/views/" + key + "_left.png"))) {
                left = storage.toPublicUrl("library/views/" + key + "_left.png");
            }
            if (!StringUtils.hasText(right) && Files.isRegularFile(storage.resolvePath("library/views/" + key + "_right.png"))) {
                right = storage.toPublicUrl("library/views/" + key + "_right.png");
            }
            if (!StringUtils.hasText(front) && StringUtils.hasText(avatar)) {
                front = avatar;
            }
            if (!StringUtils.hasText(avatar) && StringUtils.hasText(front)) {
                avatar = front;
            }
        }

        String sampleAudio = safeTrim(raw.sampleAudioUrl());
        if (StringUtils.hasText(sampleAudio)) {
            Path localAudio = storage.resolveFromPublicUrl(sampleAudio);
            if (localAudio == null || !Files.isRegularFile(localAudio)) {
                sampleAudio = "";
            }
        }
        String sampleText = firstNonBlank(raw.sampleText(), defaultSampleText(type, safeTrim(raw.name())));

        return new StudioAsset(
                key,
                type,
                safeTrim(raw.name()),
                raw.aliases() == null ? List.of() : raw.aliases(),
                "NARRATOR".equals(type) ? "" : safeTrim(raw.appearance()),
                safeTrim(raw.styleNote()),
                StringUtils.hasText(raw.voiceId()) ? raw.voiceId().trim() : "zh-CN-YunxiNeural",
                raw.speechRate() > 0.5 ? raw.speechRate() : 1.15,
                avatar,
                front,
                left,
                right,
                sampleAudio,
                sampleText
        );
    }

    private void prewarmMissingSampleAudios() {
        for (StudioAsset item : listAll()) {
            if (StringUtils.hasText(item.sampleAudioUrl())) {
                continue;
            }
            try {
                previewVoiceAudio(new VoicePreviewRequest(
                        item.assetKey(),
                        item.assetType(),
                        item.name(),
                        item.voiceId(),
                        item.speechRate(),
                        item.sampleText()
                ));
            } catch (Exception ex) {
                log.debug("预合成资产试听音频跳过 ({}): {}", item.assetKey(), ex.getMessage());
            }
        }
    }

    private String normalizeViewSlot(String view) {
        if (!StringUtils.hasText(view)) {
            return "front";
        }
        return switch (view.trim().toLowerCase()) {
            case "left" -> "left";
            case "right" -> "right";
            default -> "front";
        };
    }

    private String defaultSampleText(String type, String name) {
        if ("NARRATOR".equalsIgnoreCase(type)) {
            return "大家好，现在为您播放的是" + (StringUtils.hasText(name) ? name : "旁白") + "解说试听，节奏自然清晰。";
        }
        return "我是" + (StringUtils.hasText(name) ? name : "角色") + "，接下来的每一幕故事，就由我来演绎！";
    }

    private String safeTrim(String val) {
        return val == null ? "" : val.trim();
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (StringUtils.hasText(v)) {
                return v.trim();
            }
        }
        return "";
    }

    /** 当用户在资产管理中修改了某个角色/旁白后，自动同步更新已绑定该资产的项目记录 */
    private void propagateToActiveProjectBibles(StudioAsset asset) {
        try {
            if ("CHARACTER".equalsIgnoreCase(asset.assetType())) {
                List<CharacterBible> linked = characterBibleMapper.selectList(
                        Wrappers.<CharacterBible>lambdaQuery().eq(CharacterBible::getCharKey, asset.assetKey())
                );
                String aliasesJson = objectMapper.writeValueAsString(asset.aliases());
                for (CharacterBible row : linked) {
                    row.setName(asset.name());
                    row.setAliasesJson(aliasesJson);
                    row.setAppearanceEn(asset.appearance());
                    row.setVoiceId(asset.voiceId());
                    row.setSpeechRate(BigDecimal.valueOf(asset.speechRate()));
                    String primaryImg = firstNonBlank(asset.frontImageUrl(), asset.avatarUrl());
                    if (StringUtils.hasText(primaryImg)) {
                        row.setRefImageUrl(primaryImg);
                    }
                    characterBibleMapper.updateById(row);
                }
            } else {
                List<CharacterBible> narrators = characterBibleMapper.selectList(
                        Wrappers.<CharacterBible>lambdaQuery()
                                .eq(CharacterBible::getCharKey, "narrator")
                                .eq(CharacterBible::getStateNotes, asset.assetKey())
                );
                for (CharacterBible row : narrators) {
                    row.setName(asset.name());
                    row.setVoiceId(asset.voiceId());
                    row.setSpeechRate(BigDecimal.valueOf(asset.speechRate()));
                    characterBibleMapper.updateById(row);
                }
            }
        } catch (Exception ex) {
            log.warn("同步资产变更至项目角色表忽略异常: {}", ex.getMessage());
        }
    }

    private List<StudioAsset> buildDefaultAssets() {
        return List.of(
                new StudioAsset(
                        "narrator_yunxi",
                        "NARRATOR",
                        "沉稳男声旁白",
                        List.of(),
                        "",
                        "适合漫剧解说、悬疑故事、通用旁白",
                        "zh-CN-YunxiNeural",
                        1.15,
                        "", "", "", "", "",
                        "夜色笼罩着山巅古庙，一场意想不到的相遇悄然展开。"
                ),
                new StudioAsset(
                        "narrator_xiaoxiao",
                        "NARRATOR",
                        "温柔女声旁白",
                        List.of(),
                        "",
                        "适合美食日常、情感治愈、生活记录",
                        "zh-CN-XiaoxiaoNeural",
                        1.10,
                        "", "", "", "", "",
                        "金黄的蛋液遇上鲜红番茄，简单几步就能做出最温暖的家常味道。"
                ),
                new StudioAsset(
                        "narrator_yunjian",
                        "NARRATOR",
                        "激昂解说旁白",
                        List.of(),
                        "",
                        "适合热血爽文、快节奏科普解说",
                        "zh-CN-YunjianNeural",
                        1.20,
                        "", "", "", "", "",
                        "全场瞬间沸腾，所有人都没想到，少年竟然在绝境中一剑破局！"
                ),
                new StudioAsset(
                        "char_linfeng",
                        "CHARACTER",
                        "林风",
                        List.of("少年", "黑衣少年"),
                        "黑衣少年剑客，黑色碎发，身穿深色劲装，腰佩长剑，眼神坚毅凌厉",
                        "热血男主",
                        "zh-CN-YunjianNeural",
                        1.12,
                        "", "", "", "", "",
                        "我是林风，今日就算强敌环伺，我也绝不退后半步！"
                ),
                new StudioAsset(
                        "char_suqing",
                        "CHARACTER",
                        "苏清",
                        List.of("少女", "师妹", "白衣少女"),
                        "白衣古风少女，银饰发簪，青白飘逸汉服长裙，双眸清冷如玉",
                        "清冷女主",
                        "zh-CN-XiaoxiaoNeural",
                        1.10,
                        "", "", "", "", "",
                        "山风渐急，小心前方的阵法异动，我来为你护法。"
                )
        );
    }

    private Path resolveStoreFile() {
        return storage.resolvePath("config/asset-library.json");
    }

    private void persist(List<StudioAsset> list) {
        try {
            Path file = resolveStoreFile();
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(list);
            Files.writeString(file, json, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            log.warn("持久化保存资产库失败: {}", ex.getMessage());
        }
    }
}

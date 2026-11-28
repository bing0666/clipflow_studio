package com.clipflow.studio.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.config.AssetLibraryService;
import com.clipflow.studio.config.AssetLibraryService.StudioAsset;
import com.clipflow.studio.mapper.CharacterBibleMapper;
import com.clipflow.studio.mapper.StoryChunkMapper;
import com.clipflow.studio.model.dto.LlmSchemas;
import com.clipflow.studio.model.entity.CharacterBible;
import com.clipflow.studio.model.entity.StoryChunk;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 三层记忆管理中心（MemoryManager）：
 * 1. L1 短期工作记忆：有界 LRU 内存缓存记录近期导演微调指令（二期可平滑替换 Redis）；
 * 2. L2 结构化实体记忆：MySQL 持久化角色设定集（外貌锁定词、别名、专属音色与动态状态备注）；
 * 3. L3 跨片滚动摘要：读取上一分片压缩摘要，解决长篇小说跨幕剧情失忆问题。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryManager {

    /** L1 内存缓存最多保留的项目数上限，防止常驻进程内存泄漏 */
    private static final int MAX_L1_PROJECTS = 256;

    private final CharacterBibleMapper characterBibleMapper;
    private final StoryChunkMapper storyChunkMapper;
    private final ObjectMapper objectMapper;
    private final AssetLibraryService assetLibraryService;

    /** 项目级 L1 近期微调指令有界 LRU 映射表 */
    private final Map<Long, List<String>> l1WorkingNotes = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, List<String>> eldest) {
                    return size() > MAX_L1_PROJECTS;
                }
            }
    );

    /**
     * 追加一条 L1 短期导演指令（单项目最多保留最近 5 条）。
     */
    public void appendL1Note(Long projectId, String note) {
        synchronized (l1WorkingNotes) {
            List<String> list = new ArrayList<>(l1WorkingNotes.getOrDefault(projectId, List.of()));
            list.add(note);
            if (list.size() > 5) {
                list = new ArrayList<>(list.subList(list.size() - 5, list.size()));
            }
            l1WorkingNotes.put(projectId, list);
        }
    }

    /**
     * 获取当前项目的 L1 近期导演微调指令列表。
     */
    public List<String> getL1Notes(Long projectId) {
        synchronized (l1WorkingNotes) {
            return List.copyOf(l1WorkingNotes.getOrDefault(projectId, List.of()));
        }
    }

    /**
     * 按用户在「角色与旁白选择」中选定的资产列表绑定更新当前项目：
     * 1. 更新当前项目默认旁白音色与语速（不设外貌特征）；
     * 2. 精确启用勾选的参演角色，取消勾选的角色从本项目移除（资产库本身保留不受影响）。
     */
    public List<CharacterBible> bindProjectAssets(
            Long projectId,
            String narratorAssetKey,
            List<String> characterAssetKeys
    ) {
        StudioAsset narratorAsset = assetLibraryService.findByKey(narratorAssetKey);
        if (narratorAsset == null || !"NARRATOR".equalsIgnoreCase(narratorAsset.assetType())) {
            narratorAsset = assetLibraryService.getDefaultNarrator();
        }

        List<CharacterBible> existing = listL2Characters(projectId);
        Map<String, CharacterBible> existingByKey = existing.stream()
                .collect(Collectors.toMap(CharacterBible::getCharKey, c -> c, (a, b) -> a, LinkedHashMap::new));

        CharacterBible narratorRow = existingByKey.get("narrator");
        if (narratorRow == null) {
            narratorRow = new CharacterBible();
            narratorRow.setProjectId(projectId);
            narratorRow.setCharKey("narrator");
            narratorRow.setName(narratorAsset.name());
            narratorRow.setAliasesJson("[\"旁白\",\"解说\"]");
            narratorRow.setAppearanceEn("");
            narratorRow.setVoiceId(narratorAsset.voiceId());
            narratorRow.setSpeechRate(BigDecimal.valueOf(narratorAsset.speechRate()));
            narratorRow.setStateNotes(narratorAsset.assetKey());
            characterBibleMapper.insert(narratorRow);
        } else {
            narratorRow.setName(narratorAsset.name());
            narratorRow.setAppearanceEn("");
            narratorRow.setVoiceId(narratorAsset.voiceId());
            narratorRow.setSpeechRate(BigDecimal.valueOf(narratorAsset.speechRate()));
            narratorRow.setStateNotes(narratorAsset.assetKey());
            characterBibleMapper.updateById(narratorRow);
        }

        Set<String> targetCharKeys = characterAssetKeys == null ? Set.of() : characterAssetKeys.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .filter(k -> !k.startsWith("narrator"))
                .collect(Collectors.toCollection(LinkedHashSet::new));

        for (CharacterBible old : existing) {
            if (!"narrator".equals(old.getCharKey()) && !targetCharKeys.contains(old.getCharKey())) {
                characterBibleMapper.deleteById(old.getId());
            }
        }

        for (String key : targetCharKeys) {
            StudioAsset asset = assetLibraryService.findByKey(key);
            if (asset == null || !"CHARACTER".equalsIgnoreCase(asset.assetType())) {
                continue;
            }
            CharacterBible current = existingByKey.get(key);
            if (current == null) {
                CharacterBible entity = new CharacterBible();
                entity.setProjectId(projectId);
                entity.setCharKey(asset.assetKey());
                entity.setName(asset.name());
                entity.setAliasesJson(writeStringList(asset.aliases()));
                entity.setAppearanceEn(asset.appearance());
                entity.setVoiceId(asset.voiceId());
                entity.setSpeechRate(BigDecimal.valueOf(asset.speechRate()));
                entity.setStateNotes("");
                entity.setRefImageUrl(asset.avatarUrl());
                characterBibleMapper.insert(entity);
            } else {
                current.setName(asset.name());
                current.setAliasesJson(writeStringList(asset.aliases()));
                current.setAppearanceEn(asset.appearance());
                current.setVoiceId(asset.voiceId());
                current.setSpeechRate(BigDecimal.valueOf(asset.speechRate()));
                current.setRefImageUrl(asset.avatarUrl());
                characterBibleMapper.updateById(current);
            }
        }

        return listL2Characters(projectId);
    }

    /**
     * 工作流运行分段时同步项目的角色资产（仅从全局资产库匹配或保留已选参演角色，绝不凭空编造路人角色）。
     */
    public List<CharacterBible> syncL2Characters(
            Long projectId,
            String sourceText,
            List<LlmSchemas.ChunkBoundaryOutput.CharacterExtract> extracts
    ) {
        String text = sourceText == null ? "" : sourceText;
        List<CharacterBible> existing = listL2Characters(projectId);
        boolean hasNarrator = existing.stream().anyMatch(c -> "narrator".equals(c.getCharKey()));
        List<CharacterBible> nonNarrators = existing.stream()
                .filter(c -> !"narrator".equals(c.getCharKey()))
                .toList();

        if (!hasNarrator) {
            StudioAsset defNarrator = assetLibraryService.getDefaultNarrator();
            List<String> autoMatchedKeys = assetLibraryService.matchCharactersInText(text).stream()
                    .map(StudioAsset::assetKey)
                    .toList();
            return bindProjectAssets(projectId, defNarrator.assetKey(), autoMatchedKeys);
        }

        // 若当前项目尚未绑定任何参演角色，则尝试按正文自动匹配资产库中已有的角色
        if (nonNarrators.isEmpty()) {
            List<StudioAsset> matched = assetLibraryService.matchCharactersInText(text);
            if (!matched.isEmpty()) {
                CharacterBible nar = existing.stream().filter(c -> "narrator".equals(c.getCharKey())).findFirst().orElse(null);
                String narKey = (nar != null && StringUtils.hasText(nar.getStateNotes()) && nar.getStateNotes().startsWith("narrator_"))
                        ? nar.getStateNotes()
                        : assetLibraryService.getDefaultNarrator().assetKey();
                return bindProjectAssets(projectId, narKey, matched.stream().map(StudioAsset::assetKey).toList());
            }
        }
        return listL2Characters(projectId);
    }

    /**
     * 增量写入默认旁白与新提取的 L2 角色卡。
     */
    public List<CharacterBible> upsertL2Characters(Long projectId, List<LlmSchemas.ChunkBoundaryOutput.CharacterExtract> extracts) {
        List<CharacterBible> existing = listL2Characters(projectId);
        Map<String, CharacterBible> byKey = existing.stream()
                .collect(Collectors.toMap(CharacterBible::getCharKey, c -> c, (a, b) -> a, LinkedHashMap::new));
        Map<String, CharacterBible> byName = existing.stream()
                .filter(c -> StringUtils.hasText(c.getName()))
                .collect(Collectors.toMap(c -> c.getName().trim(), c -> c, (a, b) -> a, LinkedHashMap::new));

        // 确保每个项目默认拥有一张 narrator（旁白）配音卡
        if (!byKey.containsKey("narrator")) {
            CharacterBible narrator = new CharacterBible();
            narrator.setProjectId(projectId);
            narrator.setCharKey("narrator");
            narrator.setName("旁白");
            narrator.setAliasesJson("[\"旁白\",\"解说\"]");
            narrator.setAppearanceEn("叙事镜头视角，构图干净自然");
            narrator.setVoiceId("zh-CN-YunxiNeural");
            narrator.setSpeechRate(BigDecimal.valueOf(1.15));
            narrator.setStateNotes("主叙事视角");
            characterBibleMapper.insert(narrator);
            byKey.put("narrator", narrator);
        }

        String[] maleVoices = {"zh-CN-YunjianNeural", "zh-CN-YunyangNeural"};
        String[] femaleVoices = {"zh-CN-XiaoxiaoNeural", "zh-CN-XiaoyiNeural"};
        int idx = 0;

        for (LlmSchemas.ChunkBoundaryOutput.CharacterExtract item : extracts) {
            String trimmedName = StringUtils.hasText(item.name()) ? item.name().trim() : "";
            // 过滤英文泛化路人名（如 Home Cook / The Cook），同时按 charKey 与中文名去重
            if (!StringUtils.hasText(item.charKey())
                    || !StringUtils.hasText(trimmedName)
                    || trimmedName.matches("^[A-Za-z0-9\\s_-]+$")
                    || byKey.containsKey(item.charKey())
                    || byName.containsKey(trimmedName)) {
                continue;
            }
            CharacterBible entity = new CharacterBible();
            entity.setProjectId(projectId);
            entity.setCharKey(item.charKey());
            entity.setName(trimmedName);
            entity.setAliasesJson(writeStringList(item.aliases()));
            entity.setAppearanceEn(StringUtils.hasText(item.appearanceEn())
                    ? item.appearanceEn()
                    : "动漫主角，五官精致，服饰细节清晰");
            boolean female = "female".equalsIgnoreCase(item.gender());
            entity.setVoiceId(female ? femaleVoices[idx % femaleVoices.length] : maleVoices[idx % maleVoices.length]);
            entity.setSpeechRate(BigDecimal.valueOf(1.12));
            entity.setStateNotes("登场状态");
            characterBibleMapper.insert(entity);
            byKey.put(entity.getCharKey(), entity);
            byName.put(entity.getName().trim(), entity);
            idx++;
        }

        return new ArrayList<>(byKey.values());
    }

    /**
     * 查询项目下全部未删除的 L2 角色记忆卡。
     */
    public List<CharacterBible> listL2Characters(Long projectId) {
        return characterBibleMapper.selectList(
                Wrappers.<CharacterBible>lambdaQuery()
                        .eq(CharacterBible::getProjectId, projectId)
                        .orderByAsc(CharacterBible::getCreateTime)
        );
    }

    /**
     * 按角色名与别名做精准实体召回：仅将当前分片实际提及的角色注入 Prompt，节省上下文 Token。
     */
    public List<CharacterBible> matchRelevantCharacters(Long projectId, String text) {
        List<CharacterBible> all = listL2Characters(projectId);
        if (!StringUtils.hasText(text)) {
            return all;
        }
        List<CharacterBible> matched = new ArrayList<>();
        for (CharacterBible character : all) {
            if ("narrator".equals(character.getCharKey())) {
                matched.add(character);
                continue;
            }
            if (isCharacterMentioned(character, text)) {
                matched.add(character);
            }
        }
        return matched;
    }

    /**
     * 解析单个分镜画面中实际出场的所有角色 charKey（综合 LLM 显式标注、非旁白说话人及台词文本实体命中），
     * 确保旁白解说镜头（speakerKey=narrator）也能准确锁住画面中男女主角的脸部与服装特征。
     */
    public List<String> resolveSceneCharacterKeys(
            String speakerKey,
            List<String> explicitCharacterKeys,
            String narration,
            List<CharacterBible> projectCharacters
    ) {
        Map<String, CharacterBible> validNonNarrator = projectCharacters.stream()
                .filter(c -> !"narrator".equals(c.getCharKey()))
                .collect(Collectors.toMap(CharacterBible::getCharKey, c -> c, (a, b) -> a, LinkedHashMap::new));

        Set<String> resolved = new LinkedHashSet<>();
        if (explicitCharacterKeys != null) {
            for (String key : explicitCharacterKeys) {
                if (validNonNarrator.containsKey(key)) {
                    resolved.add(key);
                }
            }
        }
        if (StringUtils.hasText(speakerKey) && validNonNarrator.containsKey(speakerKey)) {
            resolved.add(speakerKey);
        }
        if (StringUtils.hasText(narration)) {
            for (CharacterBible c : validNonNarrator.values()) {
                if (isCharacterMentioned(c, narration)) {
                    resolved.add(c.getCharKey());
                }
            }
        }
        return new ArrayList<>(resolved);
    }

    /**
     * 将本镜所有出场角色的 L2 外貌锁定词与全局画风后缀幂等拼入分镜生图 Prompt。
     */
    public String injectCharactersAppearance(
            String basePrompt,
            List<String> sceneCharacterKeys,
            Map<String, CharacterBible> charMap,
            String stylePromptEn
    ) {
        String cleanBase = basePrompt == null ? "" : basePrompt.trim();
        List<String> appearancePrefixes = new ArrayList<>();
        if (sceneCharacterKeys != null) {
            for (String key : sceneCharacterKeys) {
                if ("narrator".equals(key)) {
                    continue;
                }
                CharacterBible c = charMap.get(key);
                if (c != null && StringUtils.hasText(c.getAppearanceEn())) {
                    String app = c.getAppearanceEn().trim();
                    String probe = app.substring(0, Math.min(14, app.length())).toLowerCase();
                    if (!cleanBase.toLowerCase().contains(probe)) {
                        appearancePrefixes.add("[" + c.getName() + ": " + app + "]");
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        if (!appearancePrefixes.isEmpty()) {
            sb.append(String.join(", ", appearancePrefixes)).append(", ");
        }
        sb.append(cleanBase);
        if (StringUtils.hasText(stylePromptEn) && !cleanBase.toLowerCase().contains(
                stylePromptEn.substring(0, Math.min(14, stylePromptEn.length())).toLowerCase())) {
            sb.append(", ").append(stylePromptEn.trim());
        }
        return sb.toString();
    }

    private boolean isCharacterMentioned(CharacterBible character, String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        if (StringUtils.hasText(character.getName()) && text.contains(character.getName())) {
            return true;
        }
        for (String alias : parseStringList(character.getAliasesJson())) {
            if (StringUtils.hasText(alias) && text.contains(alias)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 将分片压缩提取出的角色动态状态变化（如受伤、换装、获得道具）增量合并写入 L2 角色表。
     */
    public void applyEntityDeltas(Long projectId, List<LlmSchemas.CompressionOutput.EntityDelta> deltas) {
        if (deltas == null || deltas.isEmpty()) {
            return;
        }
        Map<String, CharacterBible> byKey = listL2Characters(projectId).stream()
                .collect(Collectors.toMap(CharacterBible::getCharKey, c -> c, (a, b) -> a));
        for (LlmSchemas.CompressionOutput.EntityDelta delta : deltas) {
            if (delta.charKey() == null || delta.charKey().startsWith("narrator")) {
                continue;
            }
            CharacterBible target = byKey.get(delta.charKey());
            if (target != null && StringUtils.hasText(delta.stateUpdate())) {
                String merged = StringUtils.hasText(target.getStateNotes())
                        ? target.getStateNotes() + "；" + delta.stateUpdate()
                        : delta.stateUpdate();
                if (merged.length() > 300) {
                    merged = merged.substring(merged.length() - 300);
                }
                target.setStateNotes(merged);
                characterBibleMapper.updateById(target);
            }
        }
    }

    /**
     * 读取第 currentSeq - 1 片的全局滚动摘要（L3 跨片记忆）。
     */
    public String getPreviousRollingSummary(Long projectId, int currentSeq) {
        if (currentSeq <= 1) {
            return "";
        }
        List<StoryChunk> chunks = storyChunkMapper.selectList(
                Wrappers.<StoryChunk>lambdaQuery()
                        .eq(StoryChunk::getProjectId, projectId)
                        .eq(StoryChunk::getSeq, currentSeq - 1)
                        .orderByDesc(StoryChunk::getUpdateTime)
        );
        StoryChunk prev = chunks.isEmpty() ? null : chunks.getFirst();
        return prev != null && StringUtils.hasText(prev.getRollingSummary()) ? prev.getRollingSummary() : "";
    }

    public List<String> parseAliases(String aliasesJson) {
        return parseStringList(aliasesJson);
    }

    public String writeAliases(List<String> aliases) {
        return writeStringList(aliases);
    }

    /** 反序列化 JSON 字符串数组 */
    public List<String> parseStringList(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 序列化字符串列表为 JSON 数组文本 */
    public String writeStringList(List<String> items) {
        try {
            return objectMapper.writeValueAsString(items == null ? List.of() : items);
        } catch (Exception e) {
            return "[]";
        }
    }
}

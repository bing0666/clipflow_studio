package com.clipflow.studio.config;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.agent.MemoryManager;
import com.clipflow.studio.config.AssetLibraryService.StudioAsset;
import com.clipflow.studio.mapper.CharacterBibleMapper;
import com.clipflow.studio.mapper.SceneAssetMapper;
import com.clipflow.studio.model.dto.ProjectCreateRequest;
import com.clipflow.studio.model.entity.CharacterBible;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.SceneAsset;
import com.clipflow.studio.service.ProjectService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 示例项目初始化与历史脏数据自动清洗器：
 * 1. 数据库为空时初始化默认示例项目；
 * 2. 自动清理历史遗留的英文路人角色、旁白英文描述及与当前文案无关的串台角色。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SampleProjectSeeder {

    private static final Pattern LEGACY_ENGLISH_CHAR_PREFIX = Pattern.compile("^(\\[[^\\]]*[A-Za-z]{4,}[^\\]]*\\],\\s*)+");

    private final ProjectService projectService;
    private final CharacterBibleMapper characterBibleMapper;
    private final SceneAssetMapper sceneAssetMapper;
    private final AssetLibraryService assetLibraryService;
    private final MemoryManager memoryManager;

    @EventListener(ApplicationReadyEvent.class)
    public void seedAndSanitize() {
        if (projectService.listProjects().isEmpty()) {
            String sampleNovel = """
                    暴雨倾盆的深夜，林风一脚踹开了荒废百年的山神庙大门。残破的烛火在狂风中剧烈摇晃，照亮了他满是泥泞的黑衣。
                    “谁在里面？”少年低沉的声音穿透雷鸣，右手悄然按上了腰间那柄早已崩口的断剑。
                    阴影深处，白衣少女苏清缓缓转过身，手中青灯映出她冷静如玉的双眸：“你迟到了整整三炷香，宗门追兵已经在十里之外。”
                    林风嘴角扬起一丝冷笑，将怀中发光的星辰玉简抛向半空：“他们要的是这卷禁术，可他们不知道，今夜真正入局的猎物是谁！”
                    """;
            projectService.createProject(new ProjectCreateRequest(
                    "示例漫剧：雨夜荒庙·星辰禁术",
                    "COMIC_DRAMA",
                    "anime_cel",
                    "9:16",
                    sampleNovel.trim()
            ));
            log.info("已初始化默认示例漫剧项目");
            return;
        }
        sanitizeLegacyRecords();
    }

    private void sanitizeLegacyRecords() {
        List<Project> projects = projectService.list();
        StudioAsset defNarrator = assetLibraryService.getDefaultNarrator();

        for (Project proj : projects) {
            String sourceText = proj.getSourceText() == null ? "" : proj.getSourceText();
            List<CharacterBible> chars = memoryManager.listL2Characters(proj.getId());
            Set<String> validKeys = new HashSet<>();

            for (CharacterBible c : chars) {
                if ("narrator".equals(c.getCharKey())) {
                    boolean dirty = false;
                    if (StringUtils.hasText(c.getAppearanceEn())) {
                        c.setAppearanceEn("");
                        dirty = true;
                    }
                    if (!StringUtils.hasText(c.getStateNotes()) || !c.getStateNotes().startsWith("narrator_")) {
                        c.setStateNotes(defNarrator.assetKey());
                        c.setName(defNarrator.name());
                        dirty = true;
                    }
                    if (dirty) {
                        characterBibleMapper.updateById(c);
                    }
                    continue;
                }

                String name = c.getName() == null ? "" : c.getName().trim();
                boolean asciiOnly = name.matches("^[A-Za-z0-9\\s_-]+$");
                boolean mentioned = !asciiOnly && isMentionedInText(c, sourceText);
                // 若项目未显式配置且该角色在当前文案中根本没出现（如换成了美食文案），自动移除串台角色
                boolean explicitlyConfigured = proj.getGraphJson() != null && proj.getGraphJson().contains("\"explicitSelection\":true");
                if (asciiOnly || (!explicitlyConfigured && !mentioned)) {
                    characterBibleMapper.deleteById(c.getId());
                    continue;
                }

                validKeys.add(c.getCharKey());
                // 将旧版残留英文外貌词升级为资产库中的纯中文外貌词
                if (c.getAppearanceEn() != null && c.getAppearanceEn().matches(".*[A-Za-z]{5,}.*")) {
                    StudioAsset lib = assetLibraryService.findByKey(c.getCharKey());
                    c.setAppearanceEn(lib != null && StringUtils.hasText(lib.appearance())
                            ? lib.appearance()
                            : "精致国漫角色形象，五官立体清晰");
                    characterBibleMapper.updateById(c);
                }
            }

            // 同步清理分镜中的已移除角色与旧版英文锁脸前缀
            List<SceneAsset> scenes = sceneAssetMapper.selectList(
                    Wrappers.<SceneAsset>lambdaQuery().eq(SceneAsset::getProjectId, proj.getId())
            );
            for (SceneAsset sc : scenes) {
                boolean sceneDirty = false;
                List<String> keys = memoryManager.parseStringList(sc.getCharacterKeysJson());
                List<String> kept = keys.stream().filter(validKeys::contains).toList();
                if (kept.size() != keys.size()) {
                    sc.setCharacterKeysJson(memoryManager.writeStringList(kept));
                    sceneDirty = true;
                }
                if (StringUtils.hasText(sc.getVisualPromptEn())) {
                    String cleaned = LEGACY_ENGLISH_CHAR_PREFIX.matcher(sc.getVisualPromptEn()).replaceFirst("");
                    if (!cleaned.equals(sc.getVisualPromptEn())) {
                        sc.setVisualPromptEn(cleaned);
                        sceneDirty = true;
                    }
                }
                if (sceneDirty) {
                    sceneAssetMapper.updateById(sc);
                }
            }
        }
    }

    private boolean isMentionedInText(CharacterBible c, String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        if (StringUtils.hasText(c.getName()) && text.contains(c.getName().trim())) {
            return true;
        }
        for (String alias : memoryManager.parseAliases(c.getAliasesJson())) {
            if (StringUtils.hasText(alias) && text.contains(alias.trim())) {
                return true;
            }
        }
        return false;
    }
}

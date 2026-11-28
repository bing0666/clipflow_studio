package com.clipflow.studio.agent;

import com.clipflow.studio.model.dto.LlmSchemas;
import com.clipflow.studio.model.enums.CameraMotion;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 节点内分镜质检微 Agent（StoryboardCriticAgent）：
 * 1. 校验并兜底修正非法 speakerKey；
 * 2. 检查相邻镜头运镜多样性（连续 >=2 镜重复运镜时自动轮换推拉摇移）；
 * 3. 在脚本初生阶段（allowLineSplitting=true）对超过 45 字的长句在自然标点处拆分为双镜，保持短视频节奏感。
 */
@Slf4j
@Service
public class StoryboardCriticAgent {

    /** 运镜多样性轮换序列 */
    private static final String[] MOTION_CYCLE = {"zoom_in", "pan_right", "zoom_out", "pan_left"};

    public LlmSchemas.StoryboardOutput reviewAndRefine(
            LlmSchemas.StoryboardOutput draft,
            Set<String> validSpeakerKeys,
            boolean allowLineSplitting
    ) {
        if (draft == null || draft.scenes() == null || draft.scenes().isEmpty()) {
            return draft;
        }

        List<LlmSchemas.StoryboardOutput.SceneDraft> refined = new ArrayList<>();
        String prevMotion = null;
        int sameMotionStreak = 0;
        int seq = 1;

        for (LlmSchemas.StoryboardOutput.SceneDraft scene : draft.scenes()) {
            String speaker = validSpeakerKeys.contains(scene.speakerKey()) ? scene.speakerKey() : "narrator";
            List<String> charKeys = scene.characterKeys() == null ? List.of() : scene.characterKeys();
            String motion = CameraMotion.fromCode(scene.cameraMotion()).getCode();

            // 防止连续多镜使用同一运镜造成视觉疲劳
            if (motion.equals(prevMotion)) {
                sameMotionStreak++;
                if (sameMotionStreak >= 2) {
                    motion = MOTION_CYCLE[seq % MOTION_CYCLE.length];
                    sameMotionStreak = 0;
                }
            } else {
                sameMotionStreak = 1;
            }
            prevMotion = motion;

            String narration = scene.narration() == null ? "" : scene.narration().trim();
            // 仅在 SCRIPT 初生阶段切分超长句；STORYBOARD 增强阶段不切分以保护用户已校对的分镜列表
            if (allowLineSplitting && narration.length() > 45) {
                int splitIdx = findNaturalSplit(narration);
                String part1 = narration.substring(0, splitIdx).trim();
                String part2 = narration.substring(splitIdx).trim();
                refined.add(new LlmSchemas.StoryboardOutput.SceneDraft(
                        seq++, speaker, charKeys, part1, normalizeEmotion(scene.emotion()),
                        ensurePrompt(scene.visualPromptEn(), part1), motion
                ));
                if (StringUtils.hasText(part2)) {
                    String altMotion = MOTION_CYCLE[seq % MOTION_CYCLE.length];
                    refined.add(new LlmSchemas.StoryboardOutput.SceneDraft(
                            seq++, speaker, charKeys, part2, normalizeEmotion(scene.emotion()),
                            ensurePrompt(scene.visualPromptEn() + ", dynamic close-up angle", part2), altMotion
                    ));
                }
            } else {
                refined.add(new LlmSchemas.StoryboardOutput.SceneDraft(
                        seq++, speaker, charKeys, narration, normalizeEmotion(scene.emotion()),
                        ensurePrompt(scene.visualPromptEn(), narration), motion
                ));
            }
        }

        log.debug("分镜质检微Agent优化完成: {} 镜 -> {} 镜", draft.scenes().size(), refined.size());
        return new LlmSchemas.StoryboardOutput(draft.chunkTitle(), refined);
    }

    /**
     * 在文本中点附近寻找最近的标点符号作为自然断句点。
     */
    private int findNaturalSplit(String text) {
        int mid = text.length() / 2;
        for (int offset = 0; offset < Math.max(1, mid - 6); offset++) {
            char right = text.charAt(mid + offset);
            if ("，。！？；,.!?".indexOf(right) >= 0) {
                return mid + offset + 1;
            }
            char left = text.charAt(mid - offset);
            if ("，。！？；,.!?".indexOf(left) >= 0) {
                return mid - offset + 1;
            }
        }
        return mid;
    }

    private String normalizeEmotion(String emotion) {
        if (!StringUtils.hasText(emotion)) {
            return "calm";
        }
        return switch (emotion.toLowerCase()) {
            case "tense", "angry", "sad", "excited", "whisper", "calm" -> emotion.toLowerCase();
            default -> "calm";
        };
    }

    private String ensurePrompt(String prompt, String fallbackNarration) {
        if (StringUtils.hasText(prompt)) {
            return prompt.trim();
        }
        return "cinematic anime scene illustrating: " + fallbackNarration;
    }
}

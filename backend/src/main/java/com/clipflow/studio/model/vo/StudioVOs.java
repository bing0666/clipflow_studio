package com.clipflow.studio.model.vo;

import com.clipflow.studio.model.entity.CharacterBible;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.SceneAsset;
import com.clipflow.studio.model.entity.StoryChunk;
import com.clipflow.studio.model.entity.WorkflowRun;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 面向前端工作台展示的只读视图对象（VO）集合，隔离底层数据库实体。
 */
public final class StudioVOs {

    private StudioVOs() {}

    /** 项目下拉列表摘要视图 */
    public record ProjectSummaryVO(
            Long id,
            String title,
            String category,
            String stylePreset,
            String aspectRatio,
            String finalVideoUrl,
            LocalDateTime updateTime
    ) {
        public static ProjectSummaryVO from(Project p) {
            return new ProjectSummaryVO(
                    p.getId(), p.getTitle(), p.getCategory(),
                    p.getStylePreset(), p.getAspectRatio(), p.getFinalVideoUrl(), p.getUpdateTime()
            );
        }
    }

    /** L2 角色记忆卡视图 */
    public record CharacterVO(
            Long id,
            String charKey,
            String name,
            List<String> aliases,
            String appearanceEn,
            String voiceId,
            BigDecimal speechRate,
            String stateNotes,
            String refImageUrl
    ) {
        public static CharacterVO from(CharacterBible c, List<String> aliases) {
            return new CharacterVO(
                    c.getId(), c.getCharKey(), c.getName(), aliases,
                    c.getAppearanceEn(), c.getVoiceId(), c.getSpeechRate(),
                    c.getStateNotes(), c.getRefImageUrl()
            );
        }
    }

    /** 文本分片与滚动压缩摘要视图 */
    public record ChunkVO(
            Long id,
            Integer seq,
            String title,
            String rawText,
            String rollingSummary,
            String tailExcerpt
    ) {
        public static ChunkVO from(StoryChunk c) {
            return new ChunkVO(c.getId(), c.getSeq(), c.getTitle(), c.getRawText(), c.getRollingSummary(), c.getTailExcerpt());
        }
    }

    /** 单条分镜脚本与音画资产视图（含可选的角色对口型开口差分帧 URL） */
    public record SceneVO(
            Long id,
            Long chunkId,
            Integer seq,
            String speakerKey,
            List<String> characterKeys,
            String narration,
            String emotion,
            String visualPromptEn,
            String cameraMotion,
            String imageUrl,
            String talkImageUrl,
            String videoClipUrl,
            String audioUrl,
            Integer durationMs,
            String status,
            String errorMessage
    ) {
        public static SceneVO from(SceneAsset s, List<String> characterKeys, String talkImageUrl, String videoClipUrl) {
            return new SceneVO(
                    s.getId(), s.getChunkId(), s.getSeq(), s.getSpeakerKey(),
                    characterKeys == null ? List.of() : characterKeys,
                    s.getNarration(), s.getEmotion(), s.getVisualPromptEn(),
                    s.getCameraMotion(), s.getImageUrl(), talkImageUrl, videoClipUrl, s.getAudioUrl(),
                    s.getDurationMs(), s.getStatus(), s.getErrorMessage()
            );
        }
    }

    /** 工作流运行记录视图 */
    public record WorkflowRunVO(
            Long id,
            Long projectId,
            String triggerNodeId,
            String status,
            Integer tokenUsage,
            String errorMessage,
            LocalDateTime startTime,
            LocalDateTime endTime
    ) {
        public static WorkflowRunVO from(WorkflowRun r) {
            return new WorkflowRunVO(
                    r.getId(), r.getProjectId(), r.getTriggerNodeId(), r.getStatus(),
                    r.getTokenUsage(), r.getErrorMessage(), r.getStartTime(), r.getEndTime()
            );
        }
    }

    /** 项目全量详情视图（含合并运行态后的画布 JSON、角色库、分片列表、分镜列表与最近一次运行记录） */
    public record ProjectDetailVO(
            Long id,
            String title,
            String category,
            String stylePreset,
            String stylePromptEn,
            String aspectRatio,
            String sourceText,
            String graphJson,
            String finalVideoUrl,
            Integer version,
            List<CharacterVO> characters,
            List<ChunkVO> chunks,
            List<SceneVO> scenes,
            WorkflowRunVO latestRun
    ) {}

    /** Copilot 自然语言指令执行结果视图 */
    public record CopilotResponseVO(
            String reply,
            List<String> executedActions,
            Long triggeredRunId
    ) {}
}

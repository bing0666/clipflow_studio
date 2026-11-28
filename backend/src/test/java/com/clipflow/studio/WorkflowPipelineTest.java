package com.clipflow.studio;

import com.clipflow.studio.model.dto.CopilotCommandRequest;
import com.clipflow.studio.model.dto.GraphSaveRequest;
import com.clipflow.studio.model.dto.ProjectCreateRequest;
import com.clipflow.studio.model.dto.WorkflowRunRequest;
import com.clipflow.studio.model.vo.StudioVOs;
import com.clipflow.studio.service.ProjectService;
import com.clipflow.studio.service.WorkflowRunService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 工作流端到端集成测试（使用独立内存测试库与离线 Mock 通道保证单测秒级稳定运行）。
 */
@SpringBootTest(properties = {
        "app.ai.llm.provider=mock",
        "app.ai.image.provider=mock",
        "app.ai.tts.provider=mock",
        "spring.datasource.url=jdbc:h2:mem:clipflow_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
class WorkflowPipelineTest {

    @Autowired
    private ProjectService projectService;

    @Autowired
    private WorkflowRunService workflowRunService;

    @Test
    void fullWorkflowPerSceneCacheNarratorFaceLockAndUploadShouldSucceed() throws Exception {
        Long projectId = projectService.createProject(new ProjectCreateRequest(
                "测试漫剧项目",
                "COMIC_DRAMA",
                "anime_cel",
                "9:16",
                "暴雨倾盆的深夜，林风推开了破庙大门。“谁在里面？”白衣少女苏清转身笑道：“你终于来了。”"
        ));

        StudioVOs.WorkflowRunVO run = workflowRunService.startRun(projectId, new WorkflowRunRequest(null, false));
        StudioVOs.WorkflowRunVO finished = waitUntilDone(run.id());
        assertThat(finished.status()).isEqualTo("SUCCESS");

        StudioVOs.ProjectDetailVO detail = projectService.getProjectDetail(projectId);
        assertThat(detail.chunks()).isNotEmpty();
        assertThat(detail.characters()).isNotEmpty();
        assertThat(detail.scenes()).hasSizeGreaterThanOrEqualTo(2);

        StudioVOs.SceneVO firstScene = detail.scenes().getFirst();
        assertThat(firstScene.characterKeys()).contains("char_linfeng");
        assertThat(firstScene.visualPromptEn()).contains("林风");
        assertThat(firstScene.imageUrl()).isNotBlank();
        assertThat(firstScene.audioUrl()).isNotBlank();
        assertThat(firstScene.durationMs()).isGreaterThan(0);

        String scene2OldImg = detail.scenes().get(1).imageUrl();
        String scene2OldAudio = detail.scenes().get(1).audioUrl();

        StudioVOs.ProjectDetailVO afterCanvasSave = projectService.saveGraph(
                projectId,
                new GraphSaveRequest(detail.graphJson(), null, null, null, detail.version())
        );
        assertThat(afterCanvasSave.version()).isEqualTo(detail.version() + 1);

        StudioVOs.CopilotResponseVO copilot = workflowRunService.handleCopilotCommand(
                projectId, new CopilotCommandRequest("把第1镜改成雨夜，语气紧张一点", true)
        );
        assertThat(copilot.executedActions()).isNotEmpty();
        assertThat(copilot.triggeredRunId()).isNotNull();

        StudioVOs.WorkflowRunVO partialDone = waitUntilDone(copilot.triggeredRunId());
        assertThat(partialDone.status()).isEqualTo("SUCCESS");

        StudioVOs.ProjectDetailVO afterPartial = projectService.getProjectDetail(projectId);
        assertThat(afterPartial.scenes().getFirst().imageUrl()).isNotEqualTo(firstScene.imageUrl());
        assertThat(afterPartial.scenes().get(1).imageUrl()).isEqualTo(scene2OldImg);
        assertThat(afterPartial.scenes().get(1).audioUrl()).isEqualTo(scene2OldAudio);

        MockMultipartFile uploadFile = new MockMultipartFile(
                "file", "custom.png", "image/png", new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47}
        );
        StudioVOs.SceneVO uploaded = projectService.uploadSceneImage(firstScene.id(), uploadFile);
        assertThat(uploaded.imageUrl()).contains("_upload_");
    }

    private StudioVOs.WorkflowRunVO waitUntilDone(Long runId) throws InterruptedException {
        StudioVOs.WorkflowRunVO latest = workflowRunService.getRun(runId);
        for (int i = 0; i < 80; i++) {
            if ("SUCCESS".equals(latest.status())
                    || "FAILED".equals(latest.status())
                    || "CANCELED".equals(latest.status())) {
                return latest;
            }
            Thread.sleep(250);
            latest = workflowRunService.getRun(runId);
        }
        return latest;
    }
}

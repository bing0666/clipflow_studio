package com.clipflow.studio.workflow.node;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.agent.ContextCompressor;
import com.clipflow.studio.agent.MemoryManager;
import com.clipflow.studio.agent.StructuredLlmClient;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.mapper.StoryChunkMapper;
import com.clipflow.studio.model.dto.LlmSchemas;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.entity.CharacterBible;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.StoryChunk;
import com.clipflow.studio.model.enums.NodeType;
import com.clipflow.studio.workflow.FingerprintUtils;
import com.clipflow.studio.workflow.NodeExecutionContext;
import com.clipflow.studio.workflow.NodeExecutionContext.NodeExecutionOutcome;
import com.clipflow.studio.workflow.NodeExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 节点 2（CHUNK）：段落索引无损分片与串行滚动压缩节点执行器：
 * 1. 先在后端将长文切分为带编号的原子自然段落 [P1]..[PN]；
 * 2. LLM 仅输出分片起止段落号与角色设定，Java 端无损拼接原文，防止万字长文触碰 max_tokens 截断；
 * 3. 按分片顺序同步串行压缩生成全局滚动摘要（Rolling Summary）并提取角色状态增量（Entity Delta）。
 */
@Component
@RequiredArgsConstructor
public class ChunkNodeExecutor implements NodeExecutor {

    private final StoryChunkMapper storyChunkMapper;
    private final StructuredLlmClient structuredLlmClient;
    private final MemoryManager memoryManager;
    private final ContextCompressor contextCompressor;

    @Override
    public NodeType supportedType() {
        return NodeType.CHUNK;
    }

    @Override
    public String computeDataFingerprint(Project project, GraphNode node) {
        List<StoryChunk> chunks = storyChunkMapper.selectList(
                Wrappers.<StoryChunk>lambdaQuery()
                        .eq(StoryChunk::getProjectId, project.getId())
                        .orderByAsc(StoryChunk::getSeq)
        );
        if (chunks.isEmpty()) {
            return "empty";
        }
        String joined = chunks.stream()
                .map(c -> c.getSeq() + ":" + FingerprintUtils.sha256Short(c.getRawText()) + ":" + FingerprintUtils.sha256Short(c.getRollingSummary()))
                .collect(Collectors.joining(";"));
        return FingerprintUtils.sha256Short(joined);
    }

    @Override
    public boolean hasMaterializedOutput(Project project) {
        return storyChunkMapper.selectCount(
                Wrappers.<StoryChunk>lambdaQuery().eq(StoryChunk::getProjectId, project.getId())
        ) > 0;
    }

    @Override
    public NodeExecutionOutcome execute(NodeExecutionContext context) {
        Project project = context.project();
        String source = project.getSourceText() == null ? "" : project.getSourceText().trim();
        if (!StringUtils.hasText(source)) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "原始长文本不能为空");
        }

        int maxChars = 260;
        GraphNode node = context.node();
        if (node.data() != null && node.data().config() != null && node.data().config().get("maxChunkChars") instanceof Number n) {
            maxChars = Math.max(120, n.intValue());
        }
        final int chunkLimit = maxChars;

        // 将全文预切分为带编号的原子自然段（若单段过长则按句号安全二次拆分）
        List<String> paragraphs = splitIntoAtomicParagraphs(source, Math.max(180, (int) (chunkLimit * 1.35)));
        StringBuilder indexedPreview = new StringBuilder();
        for (int i = 0; i < paragraphs.size(); i++) {
            String p = paragraphs.get(i);
            String preview = p.length() > 120 ? p.substring(0, 60) + " ... " + p.substring(p.length() - 45) : p;
            indexedPreview.append("[P").append(i + 1).append(" | ").append(p.length()).append("字] ").append(preview).append("\n");
        }

        String systemPrompt = """
                你是专业短视频编剧。输入已按自然语义编号为 [P1]..[PN]。
                请按情节完整性将段落合并切分为若干分片（每片目标约 %d 字），仅输出起止段落号 [startParagraph, endParagraph]（覆盖 1..%d 且连续不遗漏），禁止复写长原文！
                同时仅提取文中明确有中文姓名的具体角色（若为美食、风景、科普、日常旁白等无具体人物姓名的文案，characters 必须输出空数组 []！严禁编造英文角色名！角色 name 与 appearanceEn 外貌描述一律使用简洁中文）。
                严格输出 JSON：
                {"chunks":[{"seq":1,"title":"...","startParagraph":1,"endParagraph":2,"summary":"..."}],
                 "characters":[{"charKey":"char_xxx","name":"中文名","aliases":["..."],"appearanceEn":"简洁中文外貌特征","gender":"male|female"}]}
                """.formatted(chunkLimit, paragraphs.size());

        var result = structuredLlmClient.invoke(
                systemPrompt,
                indexedPreview.toString(),
                LlmSchemas.ChunkBoundaryOutput.class,
                out -> (out.chunks() == null || out.chunks().isEmpty()) ? List.of("chunks 不能为空") : List.of(),
                () -> deterministicParagraphChunking(source, paragraphs, chunkLimit),
                null
        );
        context.totalTokens().addAndGet(result.tokensUsed());

        List<ResolvedChunk> resolvedChunks = resolveLosslessChunks(paragraphs, result.value().chunks(), chunkLimit);

        storyChunkMapper.delete(Wrappers.<StoryChunk>lambdaQuery().eq(StoryChunk::getProjectId, project.getId()));
        List<CharacterBible> bibles = memoryManager.syncL2Characters(
                project.getId(),
                source,
                result.value().characters() == null ? List.of() : result.value().characters()
        );

        // 分片间同步串行压缩滚动摘要：确保第 i 片执行时第 i-1 片摘要已可靠落库
        List<Long> chunkIds = new ArrayList<>();
        String prevSummary = "";
        int seq = 1;
        for (ResolvedChunk item : resolvedChunks) {
            context.checkCancelled();
            var compRes = contextCompressor.compressRollingSummary(prevSummary, item.rawText(), bibles);
            context.totalTokens().addAndGet(compRes.tokensUsed());
            prevSummary = compRes.value().newRollingSummary();
            memoryManager.applyEntityDeltas(project.getId(), compRes.value().entityDeltas());

            StoryChunk entity = new StoryChunk();
            entity.setProjectId(project.getId());
            entity.setSeq(seq++);
            entity.setTitle(item.title());
            entity.setRawText(item.rawText());
            entity.setRollingSummary(prevSummary);
            entity.setTailExcerpt(contextCompressor.extractTailExcerpt(item.rawText()));
            storyChunkMapper.insert(entity);
            chunkIds.add(entity.getId());
        }

        return new NodeExecutionOutcome(
                "已无损切分 " + chunkIds.size() + " 个分片并同步更新滚动摘要",
                Map.of("chunkIds", chunkIds.stream().map(String::valueOf).toList()),
                null
        );
    }

    private record ResolvedChunk(String title, String rawText) {}

    private List<String> splitIntoAtomicParagraphs(String sourceText, int maxSingleParaChars) {
        String[] rawParas = sourceText.split("\\n+");
        List<String> units = new ArrayList<>();
        for (String p : rawParas) {
            String trimmed = p.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.length() <= maxSingleParaChars) {
                units.add(trimmed);
            } else {
                String[] sentences = trimmed.split("(?<=[。！？!?])");
                StringBuilder buf = new StringBuilder();
                for (String s : sentences) {
                    if (buf.length() + s.length() > maxSingleParaChars && !buf.isEmpty()) {
                        units.add(buf.toString().trim());
                        buf = new StringBuilder();
                    }
                    buf.append(s);
                }
                if (!buf.isEmpty()) {
                    units.add(buf.toString().trim());
                }
            }
        }
        if (units.isEmpty()) {
            units.add(sourceText.trim());
        }
        return units;
    }

    /**
     * 兜底对齐段落区间 [1..N]，确保无论模型返回的区间是否有缝隙，原文 100% 连续无损覆盖。
     */
    private List<ResolvedChunk> resolveLosslessChunks(
            List<String> paragraphs,
            List<LlmSchemas.ChunkBoundaryOutput.ChunkSpan> spans,
            int maxChars
    ) {
        int total = paragraphs.size();
        List<LlmSchemas.ChunkBoundaryOutput.ChunkSpan> sorted = spans.stream()
                .sorted(Comparator.comparingInt(LlmSchemas.ChunkBoundaryOutput.ChunkSpan::startParagraph))
                .toList();

        List<ResolvedChunk> out = new ArrayList<>();
        int cursor = 1;
        int idx = 1;
        for (int i = 0; i < sorted.size() && cursor <= total; i++) {
            var span = sorted.get(i);
            int end = (i == sorted.size() - 1) ? total : Math.min(total, Math.max(cursor, span.endParagraph()));
            String joined = String.join("\n", paragraphs.subList(cursor - 1, end));
            String title = StringUtils.hasText(span.title()) ? span.title().trim() : "第 " + idx + " 幕";
            out.add(new ResolvedChunk(title, joined));
            cursor = end + 1;
            idx++;
        }
        if (cursor <= total) {
            String rest = String.join("\n", paragraphs.subList(cursor - 1, total));
            out.add(new ResolvedChunk("第 " + idx + " 幕", rest));
        }
        if (out.isEmpty()) {
            return deterministicParagraphChunking("", paragraphs, maxChars).chunks().stream()
                    .map(s -> new ResolvedChunk(s.title(),
                            String.join("\n", paragraphs.subList(s.startParagraph() - 1, s.endParagraph()))))
                    .toList();
        }
        return out;
    }

    /**
     * 本地确定性段落合并与角色提取生成器（Mock 模式使用）。
     */
    private LlmSchemas.ChunkBoundaryOutput deterministicParagraphChunking(
            String sourceText,
            List<String> paragraphs,
            int maxChunkChars
    ) {
        List<LlmSchemas.ChunkBoundaryOutput.ChunkSpan> spans = new ArrayList<>();
        int start = 1;
        int accLen = 0;
        int seq = 1;
        for (int i = 0; i < paragraphs.size(); i++) {
            int pLen = paragraphs.get(i).length();
            if (accLen + pLen > maxChunkChars && accLen > 0) {
                String p0 = paragraphs.get(start - 1);
                spans.add(new LlmSchemas.ChunkBoundaryOutput.ChunkSpan(
                        seq, "第 " + seq + " 幕", start, i,
                        p0.substring(0, Math.min(45, p0.length())) + "..."
                ));
                seq++;
                start = i + 1;
                accLen = 0;
            }
            accLen += pLen;
        }
        if (start <= paragraphs.size()) {
            String p0 = paragraphs.get(start - 1);
            spans.add(new LlmSchemas.ChunkBoundaryOutput.ChunkSpan(
                    seq, "第 " + seq + " 幕", start, paragraphs.size(),
                    p0.substring(0, Math.min(45, p0.length())) + "..."
            ));
        }

        List<LlmSchemas.ChunkBoundaryOutput.CharacterExtract> chars = new ArrayList<>();
        if (sourceText.contains("林风") || sourceText.contains("少年")) {
            chars.add(new LlmSchemas.ChunkBoundaryOutput.CharacterExtract(
                    "char_linfeng", "林风", List.of("少年", "黑衣少年"),
                    "黑衣少年剑客，黑色碎发，眼神坚毅", "male"
            ));
        }
        if (sourceText.contains("苏清") || sourceText.contains("少女") || sourceText.contains("师妹")) {
            chars.add(new LlmSchemas.ChunkBoundaryOutput.CharacterExtract(
                    "char_suqing", "苏清", List.of("少女", "师妹"),
                    "白衣古风少女，银饰发簪，清冷眼眸", "female"
            ));
        }
        return new LlmSchemas.ChunkBoundaryOutput(spans, chars);
    }
}

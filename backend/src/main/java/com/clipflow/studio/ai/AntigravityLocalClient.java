package com.clipflow.studio.ai;

import com.clipflow.studio.config.AiProperties;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本机官方 Google Antigravity 本地桥接客户端：
 * 复用本机已登录的 Antigravity 凭据（无需配置第三方 API Key），同时提供：
 * 1. 文本结构化 JSON 推理（支持 agy Headless CLI 与 Python google-antigravity SDK）；
 * 2. 本机 AI 分镜生图（调用 agy 内置 image-generator 子智能体直出 9:16 竖屏漫剧插画）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AntigravityLocalClient {

    /** 常见 macOS / Linux 下 agy CLI 的安装候选路径 */
    private static final List<String> COMMON_AGY_PATHS = List.of(
            System.getProperty("user.home") + "/.local/bin/agy",
            "/opt/homebrew/bin/agy",
            "/usr/local/bin/agy",
            System.getProperty("user.home") + "/.antigravity/bin/agy"
    );

    /** 从模型返回文本中提取绝对图片路径的匹配正则 */
    private static final Pattern IMAGE_PATH_PATTERN = Pattern.compile(
            "(/[^\\s\"'`<>\\n\\r]+\\.(?:png|jpg|jpeg|webp))",
            Pattern.CASE_INSENSITIVE
    );

    /**
     * Python SDK 内联桥接脚本（只读安全推理模式）。
     */
    private static final String PYTHON_SDK_BRIDGE_SCRIPT = """
            import asyncio, json, os, sys
            try:
                from google.antigravity import Agent, LocalAgentConfig
            except ImportError as exc:
                sys.stderr.write("IMPORT_ERROR: " + str(exc))
                sys.exit(127)

            async def _run():
                prompt = sys.stdin.read()
                sys_inst = os.environ.get("AGY_SYSTEM_PROMPT", "")
                cfg = LocalAgentConfig(system_instructions=sys_inst)
                chunks = []
                async with Agent(cfg) as agent:
                    resp = await agent.chat(prompt)
                    async for token in resp:
                        chunks.append(token)
                out = {"status": "SUCCESS", "response": "".join(chunks)}
                sys.stdout.write(json.dumps(out, ensure_ascii=False))
                sys.stdout.flush()

            if __name__ == "__main__":
                asyncio.run(_run())
            """;

    /** 本机 AI 生成图片结果（字节流与真实文件扩展名） */
    public record GeneratedImagePayload(byte[] bytes, String extension) {}

    private final AiProperties aiProperties;
    private final ObjectMapper objectMapper;

    /**
     * 通过本机 Antigravity 执行结构化 JSON 文本生成请求。
     */
    public AiGateway.LlmCallResult chatJson(String systemPrompt, String userPrompt) {
        AiProperties.AntigravityConfig cfg = requireConfig();
        String mode = cfg.mode().trim().toLowerCase();
        return switch (mode) {
            case "cli" -> invokeViaCli(cfg, systemPrompt, userPrompt);
            case "sdk" -> invokeViaPythonSdk(cfg, systemPrompt, userPrompt);
            case "auto" -> invokeAuto(cfg, systemPrompt, userPrompt);
            default -> throw new BusinessException(ErrorCode.PARAMS_ERROR,
                    "不支持的 Antigravity 本地桥接模式: " + cfg.mode() + "（可选值: auto / cli / sdk）");
        };
    }

    /**
     * 通过本机 Antigravity CLI 内置的 image-generator 子智能体生成 9:16 竖屏真实漫剧插画（免外部 API Key）。
     *
     * @param visualPrompt 注入角色外貌锁定词与全局画风后的完整英文生图提示词
     * @return 生成的图片字节数组与真实文件后缀（.jpg / .png / .webp）
     */
    public GeneratedImagePayload generateImage(String visualPrompt) {
        AiProperties.AntigravityConfig cfg = requireConfig();
        String executable = resolveCliExecutable(cfg.cliPath());
        if (executable == null) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                    "本机生图需要安装官方 agy CLI，未检测到可执行文件 '" + cfg.cliPath() + "'");
        }

        // 关键：明确禁止设置 schedule 定时器，使 agy 在 image-generator 完成后立即响应式唤醒并退出返回路径
        String imageTaskPrompt = """
                Invoke the `image-generator` subagent right now to generate a high-resolution vertical 9:16 portrait (aspect ratio 9:16, tall vertical smartphone composition, NO text watermarks or UI overlays) illustration matching this exact scene description:
                %s

                IMPORTANT RULES:
                1. Call `invoke_subagent` with `TypeName: "image-generator"` immediately.
                2. Do NOT call `schedule`, `run_command`, or any timer tool — simply end your turn after calling `invoke_subagent` so the system resumes you the moment `image-generator` finishes.
                3. As soon as `image-generator` replies with the saved file path, output ONLY this JSON object and nothing else:
                {"path":"<exact_absolute_saved_file_path>"}
                """.formatted(visualPrompt == null ? "" : visualPrompt.trim());

        int timeoutSec = cfg.imageTimeoutSeconds() > 0 ? cfg.imageTimeoutSeconds() : 150;
        String coordinatorModel = StringUtils.hasText(cfg.imageAgentModel())
                ? cfg.imageAgentModel().trim()
                : "gemini-3.8-flash-low";

        List<String> cmd = new ArrayList<>();
        cmd.add(executable);
        cmd.add("-p");
        cmd.add(imageTaskPrompt);
        cmd.add("--model");
        cmd.add(coordinatorModel);
        cmd.add("--dangerously-skip-permissions");
        cmd.add("--output-format");
        cmd.add("json");
        cmd.add("--disable-slash-commands");
        cmd.add("--print-timeout");
        cmd.add(timeoutSec + "s");

        ProcessOutput out = runSubprocess(cmd, null, Map.of(), timeoutSec + 15);
        Path generatedFile = extractGeneratedImagePath(out.stdout());
        if (generatedFile == null || !Files.exists(generatedFile)) {
            String errDetail = StringUtils.hasText(out.stderr()) ? out.stderr().trim() : out.stdout().trim();
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                    "本机 Antigravity 生图未返回有效图片文件: " + errDetail);
        }

        try {
            byte[] bytes = Files.readAllBytes(generatedFile);
            String fileName = generatedFile.getFileName().toString().toLowerCase();
            String ext = fileName.endsWith(".png") ? ".png" : (fileName.endsWith(".webp") ? ".webp" : ".jpg");
            log.info("本机 Antigravity 生图完成: file={} ({} KB)", generatedFile.getFileName(), bytes.length / 1024);
            return new GeneratedImagePayload(bytes, ext);
        } catch (IOException ioe) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "读取本机 Antigravity 生成图片失败: " + ioe.getMessage());
        }
    }

    /**
     * 基于已生成的闭口分镜原画，调用本机 Antigravity 内置 image-generator 对说话角色嘴部进行局部开口编辑（用于 2D 漫剧语音对口型）。
     *
     * @param closedImagePath   本地闭口基础分镜图绝对路径
     * @param speakerName       说话角色名称（多角色同框时精准定位开口人物）
     * @param speakerAppearance 说话角色外貌描述（辅助定位同一人物面部）
     * @return 编辑后的开口说话帧字节数组与扩展名
     */
    public GeneratedImagePayload generateTalkingFrame(Path closedImagePath, String speakerName, String speakerAppearance) {
        AiProperties.AntigravityConfig cfg = requireConfig();
        String executable = resolveCliExecutable(cfg.cliPath());
        if (executable == null) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                    "本机口型编辑需要安装官方 agy CLI，未检测到可执行文件 '" + cfg.cliPath() + "'");
        }
        if (closedImagePath == null || !Files.isRegularFile(closedImagePath)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "用于生成开口帧的基础分镜原画文件不存在");
        }

        String whoClause = StringUtils.hasText(speakerAppearance)
                ? "the speaking character (" + (StringUtils.hasText(speakerName) ? speakerName + ", " : "") + speakerAppearance.trim() + ")"
                : "the main foreground speaking character";

        String editPrompt = """
                Call `invoke_subagent` immediately with `TypeName: "image-generator"` and `Role: "Anime Lip Sync Frame Editor"` to edit the existing local image at:
                %s

                Exact image editing instructions for `image-generator`:
                Edit the existing image at %s : keep the exact same image, camera framing, background, lighting, pose, clothing, hair, and eyes 100%% unchanged; ONLY change the closed mouth of %s into a clearly open speaking anime mouth (natural anime talking expression, parted lips showing subtle teeth/tongue). Keep every other character and the entire background completely identical. Maintain vertical 9:16 aspect ratio.

                IMPORTANT RULES:
                1. Do NOT call `schedule`, `run_command`, or any timer tool — simply end your turn right after calling `invoke_subagent`.
                2. As soon as `image-generator` replies with the saved file path, output ONLY this JSON object and nothing else:
                {"path":"<exact_absolute_saved_file_path>"}
                """.formatted(
                closedImagePath.toAbsolutePath(),
                closedImagePath.toAbsolutePath(),
                whoClause
        );

        int timeoutSec = cfg.imageTimeoutSeconds() > 0 ? cfg.imageTimeoutSeconds() : 150;
        String coordinatorModel = StringUtils.hasText(cfg.imageAgentModel())
                ? cfg.imageAgentModel().trim()
                : "gemini-3.8-flash-low";

        List<String> cmd = new ArrayList<>();
        cmd.add(executable);
        cmd.add("-p");
        cmd.add(editPrompt);
        cmd.add("--model");
        cmd.add(coordinatorModel);
        cmd.add("--dangerously-skip-permissions");
        cmd.add("--output-format");
        cmd.add("json");
        cmd.add("--disable-slash-commands");
        cmd.add("--print-timeout");
        cmd.add(timeoutSec + "s");

        ProcessOutput out = runSubprocess(cmd, null, Map.of(), timeoutSec + 15);
        Path generatedFile = extractGeneratedImagePath(out.stdout());
        if (generatedFile == null || !Files.exists(generatedFile)) {
            String errDetail = StringUtils.hasText(out.stderr()) ? out.stderr().trim() : out.stdout().trim();
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                    "本机 Antigravity 开口帧编辑未返回有效图片文件: " + errDetail);
        }

        try {
            byte[] bytes = Files.readAllBytes(generatedFile);
            String fileName = generatedFile.getFileName().toString().toLowerCase();
            String ext = fileName.endsWith(".png") ? ".png" : (fileName.endsWith(".webp") ? ".webp" : ".jpg");
            log.info("本机 Antigravity 角色开口帧编辑完成: file={} ({} KB)", generatedFile.getFileName(), bytes.length / 1024);
            return new GeneratedImagePayload(bytes, ext);
        } catch (IOException ioe) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "读取本机 Antigravity 开口帧图片失败: " + ioe.getMessage());
        }
    }

    /**
     * 从 agy --output-format json 的输出信封中提取生成的图片文件路径；
     * 若模型回复文本格式有变，自动兜底扫描本次会话目录 ~/.gemini/antigravity-cli/brain/{conversation_id}/ 下最新生成的图片文件。
     */
    Path extractGeneratedImagePath(String stdout) {
        if (!StringUtils.hasText(stdout)) {
            return null;
        }
        String conversationId = null;
        String responseText = stdout;
        try {
            JsonNode envelope = parseLastJsonObject(stdout);
            conversationId = envelope.path("conversation_id").asText(null);
            responseText = envelope.path("response").asText(stdout);

            // 1. 尝试直接解析 response 中的 {"path":"..."}
            try {
                JsonNode inner = parseLastJsonObject(responseText);
                String p = inner.path("path").asText(null);
                if (StringUtils.hasText(p) && Files.isRegularFile(Path.of(p.trim()))) {
                    return Path.of(p.trim());
                }
            } catch (Exception ignored) {
            }
        } catch (Exception ignored) {
        }

        // 2. 正则扫描回复文本中的绝对图片文件路径
        Matcher matcher = IMAGE_PATH_PATTERN.matcher(responseText);
        while (matcher.find()) {
            Path candidate = Path.of(matcher.group(1).trim());
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }

        // 3. 兜底扫描本次 agy 会话专属目录 ~/.gemini/antigravity-cli/brain/{conversation_id}
        if (StringUtils.hasText(conversationId)) {
            Path convDir = Path.of(System.getProperty("user.home"),
                    ".gemini", "antigravity-cli", "brain", conversationId);
            if (Files.isDirectory(convDir)) {
                try (var stream = Files.walk(convDir, 2)) {
                    Optional<Path> latestImg = stream
                            .filter(Files::isRegularFile)
                            .filter(p -> {
                                String n = p.getFileName().toString().toLowerCase();
                                return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp");
                            })
                            .max(Comparator.comparingLong(p -> p.toFile().lastModified()));
                    if (latestImg.isPresent()) {
                        return latestImg.get();
                    }
                } catch (IOException ignored) {
                }
            }
        }
        return null;
    }

    private AiProperties.AntigravityConfig requireConfig() {
        AiProperties.AntigravityConfig cfg = aiProperties.llm().antigravity();
        if (cfg == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "未配置 app.ai.llm.antigravity 参数块");
        }
        return cfg;
    }

    private AiGateway.LlmCallResult invokeAuto(
            AiProperties.AntigravityConfig cfg,
            String systemPrompt,
            String userPrompt
    ) {
        String resolvedCli = resolveCliExecutable(cfg.cliPath());
        if (resolvedCli != null) {
            return executeCliProcess(resolvedCli, cfg, systemPrompt, userPrompt);
        }
        return invokeViaPythonSdk(cfg, systemPrompt, userPrompt);
    }

    private AiGateway.LlmCallResult invokeViaCli(
            AiProperties.AntigravityConfig cfg,
            String systemPrompt,
            String userPrompt
    ) {
        String resolvedCli = resolveCliExecutable(cfg.cliPath());
        if (resolvedCli == null) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                    "未找到本机 Antigravity CLI 可执行文件 '" + cfg.cliPath()
                            + "'。请确认已安装 agy 并完成登录，或通过 AI_ANTIGRAVITY_CLI_PATH 指定绝对路径");
        }
        return executeCliProcess(resolvedCli, cfg, systemPrompt, userPrompt);
    }

    private AiGateway.LlmCallResult executeCliProcess(
            String executable,
            AiProperties.AntigravityConfig cfg,
            String systemPrompt,
            String userPrompt
    ) {
        String combinedPrompt = """
                【重要执行约束】本次调用为纯数据结构化生成任务，请不要调用任何文件读写或终端命令工具，直接根据要求输出合法的纯 JSON 对象，不要包含任何多余解释。

                【系统指令】
                %s

                【用户输入】
                %s
                """.formatted(systemPrompt == null ? "" : systemPrompt.trim(), userPrompt == null ? "" : userPrompt.trim());

        List<String> cmd = new ArrayList<>();
        cmd.add(executable);
        cmd.add("-p");
        cmd.add(combinedPrompt);
        cmd.add("--output-format");
        cmd.add("json");
        cmd.add("--disable-slash-commands");
        cmd.add("--print-timeout");
        cmd.add(cfg.timeoutSeconds() + "s");

        if (StringUtils.hasText(cfg.model())) {
            cmd.add("--model");
            cmd.add(cfg.model().trim());
        }
        if (StringUtils.hasText(cfg.effort())) {
            cmd.add("--effort");
            cmd.add(cfg.effort().trim());
        }

        ProcessOutput out = runSubprocess(cmd, null, Map.of(), cfg.timeoutSeconds() + 10);
        return parseJsonEnvelope(out, combinedPrompt, "Antigravity CLI");
    }

    private AiGateway.LlmCallResult invokeViaPythonSdk(
            AiProperties.AntigravityConfig cfg,
            String systemPrompt,
            String userPrompt
    ) {
        String sysInstruction = "请仅输出合法的纯 JSON 对象，不要使用任何外部工具，也不要输出多余解释。\n"
                + (systemPrompt == null ? "" : systemPrompt.trim());
        List<String> cmd = List.of(cfg.pythonPath(), "-c", PYTHON_SDK_BRIDGE_SCRIPT);
        ProcessOutput out = runSubprocess(
                cmd,
                userPrompt == null ? "" : userPrompt,
                Map.of("AGY_SYSTEM_PROMPT", sysInstruction, "PYTHONIOENCODING", "utf-8"),
                cfg.timeoutSeconds()
        );

        if (out.exitCode() == 127 || out.stderr().contains("IMPORT_ERROR")) {
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                    "本机既未检测到 agy 命令行，当前 Python 环境 (" + cfg.pythonPath()
                            + ") 也未安装 google-antigravity SDK。请安装 agy CLI 或执行: pip install google-antigravity");
        }
        return parseJsonEnvelope(out, sysInstruction + "\n" + userPrompt, "Antigravity Python SDK");
    }

    private AiGateway.LlmCallResult parseJsonEnvelope(ProcessOutput out, String fullInput, String channelName) {
        String stdout = out.stdout().trim();
        if (StringUtils.hasText(stdout)) {
            try {
                JsonNode root = parseLastJsonObject(stdout);
                String status = root.path("status").asText("SUCCESS");
                if (!"SUCCESS".equalsIgnoreCase(status)) {
                    String err = root.path("error").asText(out.stderr());
                    throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                            channelName + " 返回错误状态 [" + status + "]: " + err);
                }
                String content = root.path("response").asText("");
                if (!StringUtils.hasText(content) && root.has("structured_output")) {
                    content = objectMapper.writeValueAsString(root.get("structured_output"));
                }
                if (!StringUtils.hasText(content)) {
                    throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, channelName + " 返回的 response 内容为空");
                }
                int fallbackTokens = Math.max(1, (int) Math.ceil((fullInput.length() + content.length()) * 0.7));
                int totalTokens = root.path("usage").path("total_tokens").asInt(fallbackTokens);
                return new AiGateway.LlmCallResult(content, totalTokens > 0 ? totalTokens : fallbackTokens);
            } catch (BusinessException be) {
                throw be;
            } catch (Exception parseEx) {
                if (out.exitCode() == 0) {
                    int est = Math.max(1, (int) Math.ceil((fullInput.length() + stdout.length()) * 0.7));
                    return new AiGateway.LlmCallResult(stdout, est);
                }
            }
        }

        String errDetail = StringUtils.hasText(out.stderr()) ? out.stderr().trim() : stdout;
        throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                channelName + " 调用失败 (exitCode=" + out.exitCode() + "): " + errDetail);
    }

    private JsonNode parseLastJsonObject(String stdout) throws IOException {
        try {
            return objectMapper.readTree(stdout);
        } catch (Exception first) {
            String[] lines = stdout.split("\\R");
            for (int i = lines.length - 1; i >= 0; i--) {
                String line = lines[i].trim();
                if (line.startsWith("{") && line.endsWith("}")) {
                    return objectMapper.readTree(line);
                }
            }
            throw first;
        }
    }

    String resolveCliExecutable(String configuredPath) {
        if (StringUtils.hasText(configuredPath)) {
            Path direct = Path.of(configuredPath);
            if (direct.isAbsolute() || configuredPath.contains("/")) {
                return (Files.isRegularFile(direct) && Files.isExecutable(direct))
                        ? direct.toAbsolutePath().toString()
                        : null;
            }
            String pathEnv = System.getenv("PATH");
            if (StringUtils.hasText(pathEnv)) {
                for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
                    if (!StringUtils.hasText(dir)) {
                        continue;
                    }
                    Path candidate = Path.of(dir, configuredPath);
                    if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                        return candidate.toAbsolutePath().toString();
                    }
                }
            }
        }
        if ("agy".equals(configuredPath)) {
            for (String common : COMMON_AGY_PATHS) {
                Path p = Path.of(common);
                if (Files.isRegularFile(p) && Files.isExecutable(p)) {
                    return p.toAbsolutePath().toString();
                }
            }
        }
        return null;
    }

    private record ProcessOutput(int exitCode, String stdout, String stderr) {}

    private ProcessOutput runSubprocess(
            List<String> command,
            String stdinText,
            Map<String, String> extraEnv,
            int timeoutSeconds
    ) {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (extraEnv != null && !extraEnv.isEmpty()) {
            pb.environment().putAll(extraEnv);
        }
        Process process = null;
        try {
            process = pb.start();
            if (stdinText != null) {
                try (OutputStream os = process.getOutputStream()) {
                    os.write(stdinText.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            } else {
                process.getOutputStream().close();
            }

            final Process pRef = process;
            CompletableFuture<String> stdoutFuture = CompletableFuture.supplyAsync(
                    () -> readStreamFully(pRef.getInputStream())
            );
            CompletableFuture<String> stderrFuture = CompletableFuture.supplyAsync(
                    () -> readStreamFully(pRef.getErrorStream())
            );

            boolean finished = process.waitFor(Math.max(5, timeoutSeconds), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR,
                        "本机 Antigravity 调用超时（超过 " + timeoutSeconds + " 秒）");
            }

            String stdout = stdoutFuture.get(5, TimeUnit.SECONDS);
            String stderr = stderrFuture.get(5, TimeUnit.SECONDS);
            return new ProcessOutput(process.exitValue(), stdout, stderr);
        } catch (InterruptedException ie) {
            if (process != null) {
                process.destroyForcibly();
            }
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "本机 Antigravity 调用已被用户中断取消");
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            if (process != null) {
                process.destroyForcibly();
            }
            throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "启动本机 Antigravity 进程失败: " + e.getMessage());
        }
    }

    private String readStreamFully(InputStream stream) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            char[] buf = new char[2048];
            int len;
            while ((len = reader.read(buf)) != -1) {
                sb.append(buf, 0, len);
            }
        } catch (IOException ignored) {
        }
        return sb.toString();
    }
}

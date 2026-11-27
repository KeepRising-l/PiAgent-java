package com.pi.coding;

import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.ThinkingLevel;
import com.pi.ai.model.Usage;
import com.pi.ai.provider.FauxStreamFunction;
import com.pi.ai.provider.OpenAiCompletionsClient;
import com.pi.ai.stream.StreamFunction;
import com.pi.coding.core.Extension;
import com.pi.coding.core.PiConfig;
import com.pi.coding.core.SkillLoader;
import com.pi.coding.memory.MarkdownMemoryStore;
import com.pi.coding.memory.MemoryStore;
import com.pi.coding.modes.InteractiveCliMode;
import com.pi.coding.modes.PrintMode;
import com.pi.coding.modes.RpcServer;
import com.pi.coding.modes.WebServer;
import com.pi.coding.session.AgentSession;
import com.pi.coding.session.RecoveryConfig;
import com.pi.coding.session.SessionManager;
import com.pi.coding.tools.WebSearchTool;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * CLI entry point for pi-java supporting interactive CLI, -p/--print, --mode json, and --mode rpc.
 */
public final class PiMain {

    private PiMain() {
    }

    public static void main(String[] args) throws Exception {
        String mode = "text";
        boolean printFlag = false;
        boolean noSession = false;
        boolean useFaux = false;
        Path cwd = Path.of("").toAbsolutePath().normalize();
        Path sessionFile = null;
        Path sessionDir = cwd.resolve(".pi").resolve("sessions");
        PiConfig configStore = new PiConfig(PiConfig.defaultPath());
        PiConfig.Data savedCfg = configStore.load();

        String sharedMemEnv = System.getenv("PI_MEMORY_DIR");
        Path sharedMemoryDir = (sharedMemEnv != null && !sharedMemEnv.isBlank())
                ? Path.of(sharedMemEnv).toAbsolutePath().normalize()
                : null;
        String provider = envOr("PI_PROVIDER", savedCfg.provider() != null ? savedCfg.provider() : "openai");
        String modelId = envOr("PI_MODEL", savedCfg.model() != null ? savedCfg.model() : "gpt-4o-mini");
        String baseUrl = envOr("OPENAI_BASE_URL", savedCfg.baseUrl() != null ? savedCfg.baseUrl() : "https://api.openai.com/v1");
        String apiKey = envOr("OPENAI_API_KEY", savedCfg.apiKey() != null ? savedCfg.apiKey() : "");
        ThinkingLevel thinking = ThinkingLevel.OFF;
        int maxTokens = 0;
        int webPort = 3777;
        Path webDistDir = null;
        RecoveryConfig recoveryConfig = RecoveryConfig.defaults();
        String appendSystemPrompt = null;
        List<String> positional = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "-h", "--help" -> {
                    printHelp();
                    return;
                }
                case "-p", "--print" -> printFlag = true;
                case "--mode" -> mode = nextArg(args, ++i, "--mode");
                case "--port" -> webPort = Integer.parseInt(nextArg(args, ++i, "--port"));
                case "--web-dir" -> webDistDir = Path.of(nextArg(args, ++i, "--web-dir")).toAbsolutePath().normalize();
                case "--cwd" -> cwd = Path.of(nextArg(args, ++i, "--cwd")).toAbsolutePath().normalize();
                case "--session" -> sessionFile = Path.of(nextArg(args, ++i, "--session"));
                case "--session-dir" -> sessionDir = Path.of(nextArg(args, ++i, "--session-dir"));
                case "--memory-dir" -> sharedMemoryDir = Path.of(nextArg(args, ++i, "--memory-dir")).toAbsolutePath().normalize();
                case "--no-session" -> noSession = true;
                case "--provider" -> provider = nextArg(args, ++i, "--provider");
                case "--model" -> modelId = nextArg(args, ++i, "--model");
                case "--base-url" -> baseUrl = nextArg(args, ++i, "--base-url");
                case "--api-key" -> apiKey = nextArg(args, ++i, "--api-key");
                case "--thinking" -> thinking = ThinkingLevel.valueOf(nextArg(args, ++i, "--thinking").toUpperCase());
                case "--max-tokens" -> maxTokens = Integer.parseInt(nextArg(args, ++i, "--max-tokens"));
                case "--max-turns" -> recoveryConfig = recoveryConfig.withMaxTurns(Integer.parseInt(nextArg(args, ++i, "--max-turns")));
                case "--no-auto-compact" -> recoveryConfig = recoveryConfig.withAutoCompactionEnabled(false);
                case "--append-system-prompt" -> appendSystemPrompt = nextArg(args, ++i, "--append-system-prompt");
                case "--faux" -> useFaux = true;
                default -> positional.add(arg);
            }
        }

        SessionManager sessionManager;
        if (noSession) {
            sessionManager = SessionManager.inMemory(cwd);
        } else if (sessionFile != null) {
            sessionManager = SessionManager.open(sessionFile, cwd);
        } else {
            sessionManager = SessionManager.create(cwd, sessionDir);
        }

        Model model = Model.openAiCompatible(modelId, provider, baseUrl, maxTokens);
        StreamFunction streamFn = useFaux ? createDemoFauxStream() : new OpenAiCompletionsClient();

        WebServer.ApprovalGate approvalGate = "web".equals(mode) ? new WebServer.ApprovalGate() : null;
        List<Extension> extensions = approvalGate == null ? List.of() : List.of(approvalGate);

        List<SkillLoader.Skill> skills = SkillLoader.loadSkills(cwd.resolve(".pi").resolve("skills"));
        MemoryStore memoryStore = new MarkdownMemoryStore(cwd, sharedMemoryDir);
        String effectiveAppendPrompt = appendSystemPrompt;
        if ("web".equals(mode)) {
            String webHint = "Web UI Preview Capability: You are running inside the pi-java Web UI workspace. "
                    + "Whenever you create/update a .html/.htm file with write/edit OR include an ```html code block in your response, "
                    + "the right-hand panel automatically renders it live in an embedded browser preview canvas. "
                    + "When the user asks to generate or render an HTML page, visualization, or interactive widget, "
                    + "directly generate a self-contained HTML file (or ```html block) instead of claiming you cannot render HTML.";
            effectiveAppendPrompt = (effectiveAppendPrompt == null || effectiveAppendPrompt.isBlank())
                    ? webHint
                    : effectiveAppendPrompt + "\n\n" + webHint;
        }
        AgentSession session = new AgentSession(
                cwd,
                model,
                streamFn,
                apiKey,
                sessionManager,
                extensions,
                skills,
                effectiveAppendPrompt,
                recoveryConfig,
                memoryStore
        );
        session.setConfigStore(configStore);
        if (!session.hasWebSearch() && savedCfg.tavilyApiKey() != null && !savedCfg.tavilyApiKey().isBlank()) {
            session.setSearchConfig(new WebSearchTool.SearchConfig(
                    WebSearchTool.Backend.TAVILY, savedCfg.tavilyApiKey(), "https://api.tavily.com/search"
            ));
        }
        if (thinking != ThinkingLevel.OFF) {
            session.setThinkingLevel(thinking);
        }

        String prompt = String.join(" ", positional).trim();
        if ("web".equals(mode)) {
            webDistDir = resolveWebDistDir(webDistDir);
            WebServer webServer = new WebServer(session, cwd, noSession ? null : sessionDir, webDistDir, approvalGate, webPort);
            int boundPort = webServer.start();
            System.out.println("pi-java Web UI server listening at http://127.0.0.1:" + boundPort);
            if (webDistDir != null) {
                System.out.println("Serving Web UI static assets from: " + webDistDir);
            }
            CountDownLatch keepAlive = new CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                webServer.stop();
                keepAlive.countDown();
            }));
            keepAlive.await();
        } else if ("rpc".equals(mode)) {
            new RpcServer(session, cwd, noSession ? null : sessionDir, System.in, System.out).run();
        } else if ("json".equals(mode)) {
            if (prompt.isEmpty()) {
                System.err.println("Error: --mode json requires a prompt argument.");
                System.exit(1);
            }
            PrintMode.runJson(session, prompt, System.out);
        } else if (printFlag) {
            if (prompt.isEmpty()) {
                System.err.println("Error: --print requires a prompt argument.");
                System.exit(1);
            }
            PrintMode.runText(session, prompt, System.out);
        } else {
            new InteractiveCliMode(session, System.out).run(prompt);
        }
    }

    private static StreamFunction createDemoFauxStream() {
        return new FauxStreamFunction()
                .enqueueResponse(new Message.AssistantMessage(
                        List.of(new ContentBlock.TextContent("Hello from pi-java (--faux offline mode).")),
                        "openai-completions", "faux", "faux-1",
                        Usage.ZERO, StopReason.STOP, null, System.currentTimeMillis(), null
                ));
    }

    private static String nextArg(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }

    private static Path resolveWebDistDir(Path explicit) {
        if (explicit != null) {
            return explicit;
        }
        Path cwdCandidate = Path.of("web", "dist").toAbsolutePath().normalize();
        if (Files.isDirectory(cwdCandidate)) {
            return cwdCandidate;
        }
        try {
            Path codeLoc = Path.of(PiMain.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toAbsolutePath().normalize();
            Path dir = Files.isRegularFile(codeLoc) ? codeLoc.getParent() : codeLoc;
            for (int i = 0; i < 4 && dir != null; i++) {
                Path candidate = dir.resolve("web").resolve("dist").normalize();
                if (Files.isDirectory(candidate)) {
                    return candidate;
                }
                dir = dir.getParent();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String envOr(String name, String fallback) {
        String v = System.getenv(name);
        return (v == null || v.isBlank()) ? fallback : v;
    }

    private static void printHelp() {
        System.out.println("""
                pi-java - Coding agent harness in Java (CLI / JSON / RPC)

                Options:
                  -p, --print                Run single prompt and print response
                  --mode <text|json|rpc|web> Execution mode (default: text)
                  --port <n>                 Port for --mode web (default: 3777)
                  --web-dir <dir>            Static web/dist directory for --mode web
                  --cwd <dir>                Working directory
                  --session <file>           Open/resume specific JSONL session file
                  --session-dir <dir>        Directory for new session JSONL files
                  --memory-dir <dir>         Cross-project shared memory directory (env: PI_MEMORY_DIR)
                  --no-session               Disable JSONL persistence (in-memory)
                  --provider <name>          Provider id (default: openai)
                  --model <id>               Model id (env: PI_MODEL)
                  --base-url <url>           OpenAI-compatible base URL (env: OPENAI_BASE_URL)
                  --api-key <key>            API key (env: OPENAI_API_KEY)
                  --thinking <level>         off|minimal|low|medium|high
                  --max-tokens <n>           Override max_tokens per completion
                  --max-turns <n>            Max loop turns per prompt (default: 25, 0 = unlimited)
                  --no-auto-compact          Disable automatic threshold/overflow compaction
                  --faux                     Use deterministic offline faux model
                  -h, --help                 Show this help""");
    }
}

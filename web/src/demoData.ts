import {
  countDiffStats,
  DiffEntry,
  FileNode,
  MemoryItem,
  SessionSummary,
  TerminalEntry,
  TimelineItem,
  WorkspaceState,
} from './types';

export const DEMO_WORKSPACES = [
  { name: 'pi-java', path: 'd:\\PiAgent\\pi-java' },
  { name: 'playground', path: 'd:\\PiAgent\\playground' },
];

export const DEMO_SESSIONS: SessionSummary[] = [
  {
    id: 'demo-v11-recovery',
    file: '2026-11-27_v11-recovery.jsonl',
    title: '为 AgentSession 接入死循环熔断并验证测试',
    updatedAt: '2026-11-27T11:20:00Z',
    messageCount: 6,
  },
  {
    id: 'demo-memory-store',
    file: '2026-11-27_memory-store.jsonl',
    title: '设计 MarkdownMemoryStore 双作用域持久化',
    updatedAt: '2026-11-27T10:35:00Z',
    messageCount: 8,
  },
  {
    id: 'demo-retry-policy',
    file: '2026-11-27_retry-policy.jsonl',
    title: '排查 429 限流与 Retry-After 退避策略',
    updatedAt: '2026-11-27T09:15:00Z',
    messageCount: 5,
  },
];

export const DEMO_STATE: WorkspaceState = {
  sessionId: 'demo-v11-recovery',
  cwd: 'd:\\PiAgent\\pi-java',
  model: 'deepseek-v4.1-flash',
  provider: 'openai-compatible',
  baseUrl: 'https://api.openai.com/v1',
  hasApiKey: false,
  contextWindow: 128000,
  estimatedTokens: 14820,
  thinkingLevel: 'medium',
  isStreaming: false,
  requireApproval: true,
  memoryCount: 2,
  sharedMemoryDir: 'd:\\PiAgent\\shared-memory',
};

const LOOP_GUARD_DIFF = `@@ -42,10 +42,18 @@
     public synchronized AgentHooks.BeforeToolCallResult checkToolCall(
             String toolName, Map<String, Object> args, RecoveryConfig config) {
         String fp = fingerprint(toolName, args);
-        if (fp.equals(lastFingerprint)) consecutiveIdentical++;
+        if (fp.equals(lastFingerprint)) {
+            consecutiveIdentical++;
+        } else {
+            lastFingerprint = fp;
+            consecutiveIdentical = 1;
+        }
+        if (consecutiveIdentical >= config.maxConsecutiveIdenticalToolCalls() + 2) {
+            return new AgentHooks.BeforeToolCallResult(true, "Hard stop repeated loop", true);
+        }
         return AgentHooks.BeforeToolCallResult.allow();
     }`;

const AGENT_SESSION_DIFF = `@@ -118,6 +118,12 @@
         agent.setBeforeToolCall(ctx -> {
+            var guard = loopGuard.checkToolCall(ctx.toolCall().name(), ctx.args(), recoveryConfig, this::emit);
+            if (guard != null && guard.block()) {
+                return guard;
+            }
             for (Extension ext : extensions) {
                 var res = ext.onBeforeToolCall(ctx);`;

export const DEMO_TIMELINE: TimelineItem[] = [
  {
    id: 'u-1',
    kind: 'user',
    text: '检查 AgentSession 里的钩子装配，给连续重复调用同一个工具加上指纹拦截，并运行 Maven 测试验证。',
    timestamp: Date.now() - 120000,
  },
  {
    id: 'th-1',
    kind: 'thinking',
    durationMs: 1640,
    content:
      '用户希望在不修改 AgentLoop 核心循环的前提下，在 AgentSession 钩子层拦截连续相同参数的工具调用。\n' +
      '先读取 AgentSession.java 确认 wireSessionHooks 的挂载顺序，再更新 LoopGuard.java 的递归键排序指纹逻辑，最后通过 mvn test 验证。',
  },
  {
    id: 'tc-1',
    toolCallId: 'call_read_1',
    kind: 'tool',
    toolName: 'read',
    args: { path: 'pi-coding-agent/src/main/java/com/pi/coding/session/AgentSession.java', offset: 110, limit: 45 },
    status: 'success',
    durationMs: 18,
    output:
      '110: private void wireSessionHooks() {\n' +
      '111:     agent.setPrepareNextTurn(...);\n' +
      '112:     agent.setBeforeToolCall(ctx -> {\n' +
      '113:         AgentHooks.BeforeToolCallResult guardResult = loopGuard.checkToolCall(...);\n' +
      '114:         ...\n' +
      '115:     });',
  },
  {
    id: 'tc-2',
    toolCallId: 'call_edit_1',
    kind: 'tool',
    toolName: 'edit',
    args: {
      path: 'pi-coding-agent/src/main/java/com/pi/coding/session/LoopGuard.java',
      edits: [{ oldText: 'if (fp.equals(lastFingerprint)) consecutiveIdentical++;', newText: 'if (fp.equals(lastFingerprint)) { ... }' }],
    },
    status: 'success',
    durationMs: 24,
    output: 'Successfully replaced 1 block(s) in pi-coding-agent/src/main/java/com/pi/coding/session/LoopGuard.java',
    diff: LOOP_GUARD_DIFF,
  },
  {
    id: 'tc-3',
    toolCallId: 'call_bash_pending',
    kind: 'tool',
    toolName: 'bash',
    args: { command: 'mvn -f pom.xml test' },
    status: 'waiting_approval',
  },
  {
    id: 'apr-demo-1',
    approvalId: 'apr_demo_mvn',
    toolCallId: 'call_bash_pending',
    kind: 'approval',
    toolName: 'bash',
    args: { command: 'mvn -f pom.xml test' },
    status: 'pending',
  },
];

export const DEMO_DIFFS: DiffEntry[] = [
  {
    id: 'diff-1',
    path: 'pi-coding-agent/src/main/java/com/pi/coding/session/LoopGuard.java',
    toolName: 'edit',
    diff: LOOP_GUARD_DIFF,
    ...countDiffStats(LOOP_GUARD_DIFF),
  },
  {
    id: 'diff-2',
    path: 'pi-coding-agent/src/main/java/com/pi/coding/session/AgentSession.java',
    toolName: 'edit',
    diff: AGENT_SESSION_DIFF,
    ...countDiffStats(AGENT_SESSION_DIFF),
  },
];

export const DEMO_TERMINAL: TerminalEntry[] = [
  {
    id: 'term-1',
    command: 'mvn -f pom.xml -pl pi-ai test',
    output:
      '[INFO] Running com.pi.ai.provider.OpenAiCompletionsClientTest\n' +
      '[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0\n' +
      '[INFO] Running com.pi.ai.util.ContextOverflowTest\n' +
      '[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0\n' +
      '[INFO] BUILD SUCCESS',
    status: 'success',
    durationMs: 2410,
    timestamp: '20:25:24',
  },
];

export const DEMO_FILE_TREE: FileNode[] = [
  {
    name: 'pi-ai',
    path: 'pi-ai',
    type: 'dir',
    children: [
      {
        name: 'src/main/java/com/pi/ai/provider/OpenAiCompletionsClient.java',
        path: 'pi-ai/src/main/java/com/pi/ai/provider/OpenAiCompletionsClient.java',
        type: 'file',
      },
      {
        name: 'src/main/java/com/pi/ai/provider/RetryPolicy.java',
        path: 'pi-ai/src/main/java/com/pi/ai/provider/RetryPolicy.java',
        type: 'file',
      },
      {
        name: 'src/main/java/com/pi/ai/util/ContextOverflow.java',
        path: 'pi-ai/src/main/java/com/pi/ai/util/ContextOverflow.java',
        type: 'file',
      },
    ],
  },
  {
    name: 'pi-agent-core',
    path: 'pi-agent-core',
    type: 'dir',
    children: [
      {
        name: 'src/main/java/com/pi/agent/Agent.java',
        path: 'pi-agent-core/src/main/java/com/pi/agent/Agent.java',
        type: 'file',
      },
      {
        name: 'src/main/java/com/pi/agent/loop/AgentLoop.java',
        path: 'pi-agent-core/src/main/java/com/pi/agent/loop/AgentLoop.java',
        type: 'file',
      },
    ],
  },
  {
    name: 'pi-coding-agent',
    path: 'pi-coding-agent',
    type: 'dir',
    children: [
      {
        name: 'src/main/java/com/pi/coding/session/AgentSession.java',
        path: 'pi-coding-agent/src/main/java/com/pi/coding/session/AgentSession.java',
        type: 'file',
      },
      {
        name: 'src/main/java/com/pi/coding/session/LoopGuard.java',
        path: 'pi-coding-agent/src/main/java/com/pi/coding/session/LoopGuard.java',
        type: 'file',
      },
      {
        name: 'src/main/java/com/pi/coding/memory/MarkdownMemoryStore.java',
        path: 'pi-coding-agent/src/main/java/com/pi/coding/memory/MarkdownMemoryStore.java',
        type: 'file',
      },
      {
        name: 'src/main/java/com/pi/coding/modes/WebServer.java',
        path: 'pi-coding-agent/src/main/java/com/pi/coding/modes/WebServer.java',
        type: 'file',
      },
    ],
  },
  { name: 'pom.xml', path: 'pom.xml', type: 'file' },
  { name: 'README.md', path: 'README.md', type: 'file' },
];

export const DEMO_FILE_PREVIEWS: Record<string, string> = {
  'pi-coding-agent/src/main/java/com/pi/coding/session/LoopGuard.java': `public final class LoopGuard {\n    private int turnCount = 0;\n    private String lastFingerprint = null;\n    private int consecutiveIdentical = 0;\n\n    public synchronized AgentHooks.BeforeToolCallResult checkToolCall(\n            String toolName, Map<String, Object> args, RecoveryConfig config,\n            Consumer<AgentSessionEvent> emit) {\n        String fp = fingerprint(toolName, args);\n        ...\n    }\n}`,
  'pi-agent-core/src/main/java/com/pi/agent/loop/AgentLoop.java': `// Two-level agent loop: inner tool/steering loop + outer follow-up loop\nwhile (true) {\n    boolean hasMoreToolCalls = true;\n    while (hasMoreToolCalls || !pendingMessages.isEmpty()) {\n        Message.AssistantMessage assistantMsg = streamAssistantResponse(...);\n        ...\n    }\n}`,
  'pom.xml': `<project>\n  <groupId>com.pi</groupId>\n  <artifactId>pi-java-parent</artifactId>\n  <packaging>pom</packaging>\n  <modules>\n    <module>pi-ai</module>\n    <module>pi-agent-core</module>\n    <module>pi-coding-agent</module>\n  </modules>\n</project>`,
};

export const DEMO_MEMORIES: MemoryItem[] = [
  {
    id: 'java-style',
    scope: 'shared',
    type: 'preference',
    title: 'Java 17 编码风格偏好',
    tags: ['java', 'style'],
    updatedAt: '2026-11-27T11:30:00Z',
    content: '优先使用 Java 17 record 与 sealed interface，保持零多余框架依赖，所有改动后运行 mvn test 验证。',
  },
  {
    id: 'windows-powershell',
    scope: 'project',
    type: 'feedback',
    title: 'PowerShell UTF-8 参数转义',
    tags: ['windows', 'powershell'],
    updatedAt: '2026-11-27T08:10:00Z',
    content: '在 Windows PowerShell 启动 Java 时，"-Dfile.encoding=UTF-8" 必须加双引号防止按句点拆词。',
  },
];

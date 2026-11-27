import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  ArrowUp,
  CheckCircle2,
  Circle,
  ListChecks,
  Minimize2,
  PanelLeft,
  PanelRightOpen,
  Square,
} from 'lucide-react';
import {
  abortRun,
  buildTimelineFromMessages,
  createNewSession,
  fetchDiffs,
  fetchFileContent,
  fetchFiles,
  fetchMemories,
  fetchModels,
  fetchSessions,
  fetchState,
  parseGitDiffToEntries,
  resolveApproval,
  resolveQuestion,
  sendPrompt,
  switchModelApi,
  switchSession,
  triggerCompact,
  updateConfig,
} from './api';
import {
  DEMO_DIFFS,
  DEMO_FILE_PREVIEWS,
  DEMO_FILE_TREE,
  DEMO_MEMORIES,
  DEMO_SESSIONS,
  DEMO_STATE,
  DEMO_TERMINAL,
  DEMO_TIMELINE,
  DEMO_WORKSPACES,
} from './demoData';
import { extractLatestHtmlBlock, MarkdownEditorial } from './components/MarkdownEditorial';
import { MemoryModal } from './components/MemoryModal';
import { ModelSwitcher } from './components/ModelSwitcher';
import { HtmlPreviewState, RightPanel, RightTab } from './components/RightPanel';
import { SettingsModal } from './components/SettingsModal';
import { Sidebar } from './components/Sidebar';
import {
  ApprovalBar,
  QuestionBar,
  SystemNoteBar,
  ThinkingBlock,
  ToolCallCard,
} from './components/TimelineBlocks';
import {
  DiffEntry,
  FileNode,
  MemoryItem,
  SessionSummary,
  TerminalEntry,
  TimelineItem,
  TodoItem,
  WorkspaceState,
} from './types';

const DEMO_MODELS = [
  'workbuddy-ai/deepseek-v4.1-flash-sg',
  'deepseek-v4.1-flash',
  'claude-sonnet-4-5',
  'gpt-4o',
];

function formatTokens(n: number): string {
  if (n >= 1000) return `${(n / 1000).toFixed(1)}k`;
  return String(n);
}

export default function App() {
  const [mode, setMode] = useState<'live' | 'demo'>('demo');
  const [leftOpen, setLeftOpen] = useState(true);
  const [rightOpen, setRightOpen] = useState(true);
  const [rightWidth, setRightWidth] = useState(392);
  const [rightTab, setRightTab] = useState<RightTab>('diff');

  const [state, setState] = useState<WorkspaceState>(DEMO_STATE);
  const [sessions, setSessions] = useState<SessionSummary[]>(DEMO_SESSIONS);
  const [timeline, setTimeline] = useState<TimelineItem[]>(DEMO_TIMELINE);
  const [diffs, setDiffs] = useState<DiffEntry[]>(DEMO_DIFFS);
  const [fileTree, setFileTree] = useState<FileNode[]>(DEMO_FILE_TREE);
  const [selectedFile, setSelectedFile] = useState<{ path: string; content: string } | null>(null);
  const [terminalLogs, setTerminalLogs] = useState<TerminalEntry[]>(DEMO_TERMINAL);
  const [memories, setMemories] = useState<MemoryItem[]>(DEMO_MEMORIES);
  const [memoryModalOpen, setMemoryModalOpen] = useState(false);
  const [settingsModalOpen, setSettingsModalOpen] = useState(false);
  const [models, setModels] = useState<string[]>(DEMO_MODELS);
  const [todos, setTodos] = useState<TodoItem[]>([]);
  const [todoExpanded, setTodoExpanded] = useState(false);
  const [htmlPreview, setHtmlPreview] = useState<HtmlPreviewState | null>(null);

  const openHtmlPreview = useCallback((html: string, title: string, sourcePath?: string) => {
    setHtmlPreview({ html, title, sourcePath, updatedAt: Date.now() });
    setRightOpen(true);
    setRightTab('preview');
    setRightWidth((prev) => Math.max(prev, 480));
  }, []);

  const [input, setInput] = useState('');
  const [compacting, setCompacting] = useState(false);

  const scrollEndRef = useRef<HTMLDivElement>(null);
  const textareaRef = useRef<HTMLTextAreaElement>(null);
  const thinkingStartedAtRef = useRef<number>(Date.now());
  const eventSourceRef = useRef<EventSource | null>(null);
  const cwdRef = useRef<string>(state.cwd);
  cwdRef.current = state.cwd;
  const resizingRef = useRef<{ active: boolean; startX: number; startW: number }>({
    active: false,
    startX: 0,
    startW: 392,
  });

  // Auto-scroll conversation stream
  useEffect(() => {
    scrollEndRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' });
  }, [timeline]);

  // Drag resize handlers for right split-pane
  useEffect(() => {
    const onMove = (e: MouseEvent) => {
      if (!resizingRef.current.active) return;
      const delta = resizingRef.current.startX - e.clientX;
      const next = Math.max(280, Math.min(640, resizingRef.current.startW + delta));
      setRightWidth(next);
    };
    const onUp = () => {
      if (resizingRef.current.active) {
        resizingRef.current.active = false;
        document.body.style.cursor = '';
      }
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
    return () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
  }, []);

  const refreshAuxiliaryPanels = useCallback(async () => {
    try {
      const [sessRes, filesRes, diffRes, memRes] = await Promise.all([
        fetchSessions(),
        fetchFiles(),
        fetchDiffs(),
        fetchMemories(),
      ]);
      setSessions(sessRes.sessions);
      setFileTree(filesRes.tree);
      setDiffs(parseGitDiffToEntries(diffRes.gitDiff, diffRes.toolDiffs));
      setMemories(memRes.memories);
    } catch {
      // ignore if offline
    }
  }, []);

  const refreshModels = useCallback(async () => {
    if (mode !== 'live') return;
    try {
      const res = await fetchModels();
      setModels(res.models.length > 0 ? res.models : [res.current]);
    } catch {
      // ignore
    }
  }, [mode]);

  const connectLiveBackend = useCallback(async () => {
    try {
      const data = await fetchState();
      setMode('live');
      setState(data);
      setTodos(data.todos || []);
      setTimeline(buildTimelineFromMessages(data.messages, data.pendingApprovals, data.pendingQuestions || []));
      setTerminalLogs([]);
      await refreshAuxiliaryPanels();
      fetchModels()
        .then((res) => setModels(res.models.length > 0 ? res.models : [res.current]))
        .catch(() => setModels([data.model]));

      eventSourceRef.current?.close();
      const es = new EventSource('/api/events');
      eventSourceRef.current = es;

      es.onmessage = (ev) => {
        try {
          const payload = JSON.parse(ev.data);
          handleLiveEvent(payload);
        } catch {
          // ignore malformed SSE
        }
      };
      es.onerror = () => {
        // Keep UI calm on transient SSE reconnect
      };
    } catch {
      setMode('demo');
    }
  }, [refreshAuxiliaryPanels]);

  useEffect(() => {
    connectLiveBackend();
    return () => {
      eventSourceRef.current?.close();
    };
  }, [connectLiveBackend]);

  const handleLiveEvent = useCallback(
    (ev: Record<string, unknown>) => {
      const type = String(ev.type || '');

      if (type === 'agent_start') {
        setState((prev) => ({ ...prev, isStreaming: true }));
        return;
      }

      if (type === 'message_update') {
        const ame = ev.assistantMessageEvent as Record<string, unknown> | undefined;
        if (!ame) return;
        const ameType = String(ame.type || '');

        if (ameType === 'thinking_start') {
          thinkingStartedAtRef.current = Date.now();
          setTimeline((prev) => [
            ...prev,
            {
              id: `think-live-${Date.now()}`,
              kind: 'thinking',
              content: '',
              durationMs: 0,
              streaming: true,
            },
          ]);
        } else if (ameType === 'thinking_delta') {
          const delta = String(ame.delta || '');
          setTimeline((prev) => {
            const copy = [...prev];
            const last = copy[copy.length - 1];
            if (last && last.kind === 'thinking' && last.streaming) {
              copy[copy.length - 1] = { ...last, content: last.content + delta };
              return copy;
            }
            return [
              ...copy,
              { id: `think-live-${Date.now()}`, kind: 'thinking', content: delta, durationMs: 0, streaming: true },
            ];
          });
        } else if (ameType === 'thinking_end') {
          const dur = Date.now() - thinkingStartedAtRef.current;
          setTimeline((prev) => {
            const copy = [...prev];
            const last = copy[copy.length - 1];
            if (last && last.kind === 'thinking' && last.streaming) {
              copy[copy.length - 1] = { ...last, streaming: false, durationMs: dur };
            }
            return copy;
          });
        } else if (ameType === 'text_delta') {
          const delta = String(ame.delta || '');
          setTimeline((prev) => {
            const copy = [...prev];
            const last = copy[copy.length - 1];
            if (last && last.kind === 'assistant' && last.streaming) {
              copy[copy.length - 1] = { ...last, text: last.text + delta };
              return copy;
            }
            return [
              ...copy,
              { id: `asst-live-${Date.now()}`, kind: 'assistant', text: delta, streaming: true },
            ];
          });
        }
        return;
      }

      if (type === 'message_end') {
        const msg = ev.message as Record<string, unknown> | undefined;
        if (msg?.role === 'assistant') {
          const stopReason = typeof msg.stopReason === 'string' ? msg.stopReason : undefined;
          const errorMessage = typeof msg.errorMessage === 'string' ? msg.errorMessage : undefined;
          const blocks = Array.isArray(msg.content) ? (msg.content as Array<{ type?: string; text?: string }>) : [];
          const fullText = blocks
            .filter((b) => b.type === 'text' && b.text)
            .map((b) => b.text)
            .join('');
          const detectedHtml = extractLatestHtmlBlock(fullText);
          if (detectedHtml) {
            openHtmlPreview(detectedHtml, 'HTML 实时预览');
          }
          setTimeline((prev) => {
            const copy = [...prev];
            const last = copy[copy.length - 1];
            if (last && last.kind === 'assistant' && last.streaming) {
              copy[copy.length - 1] = { ...last, streaming: false, stopReason, errorMessage };
              return copy;
            }
            if (errorMessage) {
              copy.push({
                id: `asst-err-${Date.now()}`,
                kind: 'assistant',
                text: '',
                stopReason,
                errorMessage,
              });
            }
            return copy;
          });
        }
        return;
      }

      if (type === 'tool_execution_start') {
        const toolCallId = String(ev.toolCallId || '');
        const toolName = String(ev.toolName || '');
        const args = (ev.args as Record<string, unknown>) || {};
        setTimeline((prev) => [
          ...prev,
          {
            id: `tool-${toolCallId}`,
            toolCallId,
            kind: 'tool',
            toolName,
            args,
            status: 'running',
          },
        ]);
        if (toolName === 'bash') {
          setTerminalLogs((prev) => [
            ...prev,
            {
              id: toolCallId,
              command: String(args.command || ''),
              output: '',
              status: 'running',
              timestamp: new Date().toLocaleTimeString('zh-CN'),
            },
          ]);
        }
        return;
      }

      if (type === 'approval_required') {
        const approvalId = String(ev.approvalId || '');
        const toolCallId = String(ev.toolCallId || '');
        const toolName = String(ev.toolName || '');
        const args = (ev.args as Record<string, unknown>) || {};
        setTimeline((prev) => {
          const updated = prev.map((it) =>
            it.kind === 'tool' && it.toolCallId === toolCallId
              ? { ...it, status: 'waiting_approval' as const }
              : it
          );
          return [
            ...updated,
            {
              id: `apr-${approvalId}`,
              approvalId,
              toolCallId,
              kind: 'approval',
              toolName,
              args,
              status: 'pending',
            },
          ];
        });
        return;
      }

      if (type === 'approval_resolved') {
        const approvalId = String(ev.approvalId || '');
        const toolCallId = String(ev.toolCallId || '');
        const approved = Boolean(ev.approved);
        setTimeline((prev) =>
          prev.map((it) => {
            if (it.kind === 'approval' && it.approvalId === approvalId) {
              return { ...it, status: approved ? 'approved' : 'denied' };
            }
            if (it.kind === 'tool' && it.toolCallId === toolCallId) {
              return { ...it, status: approved ? 'running' : 'denied' };
            }
            return it;
          })
        );
        return;
      }

      if (type === 'tool_execution_end') {
        const toolCallId = String(ev.toolCallId || '');
        const toolName = String(ev.toolName || '');
        const isError = Boolean(ev.isError);
        const durationMs = typeof ev.durationMs === 'number' ? ev.durationMs : undefined;
        const resultObj = ev.result as Record<string, unknown> | undefined;
        const contentBlocks = (resultObj?.content as Array<{ text?: string }>) || [];
        const output = contentBlocks.map((b) => b.text || '').join('\n');
        const details = resultObj?.details as Record<string, unknown> | undefined;
        const diff = typeof details?.diff === 'string' ? details.diff : undefined;

        setTimeline((prev) =>
          prev.map((it) =>
            it.kind === 'tool' && it.toolCallId === toolCallId
              ? {
                  ...it,
                  output,
                  diff,
                  durationMs,
                  status: it.status === 'denied' ? 'denied' : isError ? 'error' : 'success',
                }
              : it
          )
        );

        if (toolName === 'bash') {
          setTerminalLogs((prev) =>
            prev.map((log) =>
              log.id === toolCallId
                ? { ...log, output, durationMs, status: isError ? 'error' : 'success' }
                : log
            )
          );
        }
        if (toolName === 'edit' || toolName === 'write' || toolName.startsWith('memory_')) {
          refreshAuxiliaryPanels();
        }
        if ((toolName === 'write' || toolName === 'edit') && !isError) {
          const writtenPath = typeof details?.path === 'string' ? details.path : '';
          if (/\.(html?|htm)$/i.test(writtenPath)) {
            const normCwd = cwdRef.current.replace(/\\/g, '/').replace(/\/+$/, '');
            const normWritten = writtenPath.replace(/\\/g, '/');
            const relPath = normWritten.toLowerCase().startsWith(normCwd.toLowerCase() + '/')
              ? normWritten.slice(normCwd.length + 1)
              : normWritten;
            const title = relPath.split('/').pop() || 'HTML 预览';
            fetchFileContent(relPath)
              .then((fileRes) => openHtmlPreview(fileRes.content, title, relPath))
              .catch(() => {});
          }
        }
        return;
      }

      if (type === 'auto_retry_start') {
        setTimeline((prev) => [
          ...prev,
          {
            id: `retry-${Date.now()}`,
            kind: 'system_note',
            badge: `自动重试 ${ev.attempt}/${ev.maxAttempts}`,
            text: `${ev.errorMessage || '瞬时错误'}，等待 ${ev.delayMs}ms 后重发…`,
            tone: 'warn',
          },
        ]);
        return;
      }

      if (type === 'compaction_end') {
        setTimeline((prev) => [
          ...prev,
          {
            id: `cmp-${Date.now()}`,
            kind: 'system_note',
            badge: `上下文压缩 · ${ev.reason || 'manual'}`,
            text: ev.compacted
              ? `压缩前约 ${ev.tokensBefore} tokens${ev.willRetry ? '，正在自动续跑…' : '，已清理早期上下文。'}`
              : '当前消息数不足，已跳过压缩。',
            tone: 'neutral',
          },
        ]);
        return;
      }

      if (type === 'loop_guard_triggered') {
        setTimeline((prev) => [
          ...prev,
          {
            id: `lg-${Date.now()}`,
            kind: 'system_note',
            badge: `熔断保护 · ${ev.guardType}`,
            text: String(ev.reason || ''),
            tone: 'warn',
          },
        ]);
        return;
      }

      if (type === 'user_question_required') {
        const questionId = String(ev.questionId || '');
        const toolCallId = String(ev.toolCallId || '');
        const question = String(ev.question || '');
        const options = Array.isArray(ev.options) ? ev.options.map(String) : [];
        setTimeline((prev) => [
          ...prev,
          {
            id: `q-${questionId}`,
            questionId,
            toolCallId,
            kind: 'question',
            question,
            options,
            status: 'pending',
          },
        ]);
        return;
      }

      if (type === 'user_question_resolved') {
        const questionId = String(ev.questionId || '');
        const answer = String(ev.answer || '');
        setTimeline((prev) =>
          prev.map((it) =>
            it.kind === 'question' && it.questionId === questionId
              ? { ...it, status: 'answered', answer }
              : it
          )
        );
        return;
      }

      if (type === 'todos_updated') {
        if (Array.isArray(ev.todos)) {
          setTodos(ev.todos as TodoItem[]);
        }
        return;
      }

      if (type === 'model_changed') {
        const nextModel = String(ev.model || '');
        const nextBaseUrl = typeof ev.baseUrl === 'string' ? ev.baseUrl : undefined;
        const nextHasKey = typeof ev.hasApiKey === 'boolean' ? ev.hasApiKey : undefined;
        const nextSearch = typeof ev.webSearchEnabled === 'boolean' ? ev.webSearchEnabled : undefined;
        if (nextModel) {
          setState((prev) => ({
            ...prev,
            model: nextModel,
            baseUrl: nextBaseUrl ?? prev.baseUrl,
            hasApiKey: nextHasKey ?? prev.hasApiKey,
            webSearchEnabled: nextSearch ?? prev.webSearchEnabled,
          }));
          setModels((prev) => (prev.includes(nextModel) ? prev : [nextModel, ...prev]));
        }
        return;
      }

      if (type === 'agent_settled') {
        setState((prev) => ({ ...prev, isStreaming: false }));
        fetchState()
          .then((fresh) => setState(fresh))
          .catch(() => {});
        refreshAuxiliaryPanels();
      }
    },
    [openHtmlPreview, refreshAuxiliaryPanels]
  );

  // Interactive Demo Mode simulator
  const handleDemoApproval = (approvalId: string, approved: boolean) => {
    setTimeline((prev) =>
      prev.map((it) => {
        if (it.kind === 'approval' && it.approvalId === approvalId) {
          return { ...it, status: approved ? 'approved' : 'denied' };
        }
        if (it.kind === 'tool' && it.status === 'waiting_approval') {
          return { ...it, status: approved ? 'running' : 'denied' };
        }
        return it;
      })
    );

    if (!approved) {
      setTimeline((prev) => [
        ...prev,
        {
          id: `asst-deny-${Date.now()}`,
          kind: 'assistant',
          text: '已尊重你的选择，取消执行该高危命令。如果你希望我改用只读方式检查或调整命令参数，直接告诉我即可。',
        },
      ]);
      return;
    }

    setState((prev) => ({ ...prev, isStreaming: true }));
    const logId = `term-${Date.now()}`;
    setTerminalLogs((prev) => [
      ...prev,
      {
        id: logId,
        command: 'mvn -f pom.xml test',
        output: 'Running reactor unit tests...',
        status: 'running',
        timestamp: new Date().toLocaleTimeString('zh-CN'),
      },
    ]);

    setTimeout(() => {
      const mvnOut =
        '[INFO] pi-ai ........... Tests run: 10, Failures: 0\n' +
        '[INFO] pi-agent-core ... Tests run: 3, Failures: 0\n' +
        '[INFO] pi-coding-agent . Tests run: 18, Failures: 0\n' +
        '[INFO] BUILD SUCCESS (5.4s)';

      setTimeline((prev) => [
        ...prev.map((it) =>
          it.kind === 'tool' && it.status === 'running'
            ? { ...it, status: 'success' as const, durationMs: 5412, output: mvnOut }
            : it
        ),
        {
          id: `asst-done-${Date.now()}`,
          kind: 'assistant',
          text:
            '已完成 `LoopGuard` 重复调用指纹检测与 `AgentSession` 钩子挂载，并跑通全模块测试：\n\n' +
            '- **指纹归一化**：递归按 Key 排序序列化 `args`，避免 `{"a":1,"b":2}` 与 `{"b":2,"a":1}` 绕过检测。\n' +
            '- **分级熔断**：连续第 3 次相同调用先返回纠偏错误提示模型换思路；若无视警告继续重复至第 5 次则强制 `terminate = true` 退出。\n' +
            '- **验证结果**：3 个模块共 **31 / 31** 个测试用例全部通过，零回归问题。',
        },
      ]);
      setTerminalLogs((prev) =>
        prev.map((l) => (l.id === logId ? { ...l, output: mvnOut, status: 'success', durationMs: 5412 } : l))
      );
      setState((prev) => ({ ...prev, isStreaming: false, estimatedTokens: prev.estimatedTokens + 1850 }));
    }, 950);
  };

  const handleDemoPrompt = (text: string) => {
    setTimeline((prev) => [...prev, { id: `u-${Date.now()}`, kind: 'user', text, timestamp: Date.now() }]);
    setState((prev) => ({ ...prev, isStreaming: true }));

    setTimeout(() => {
      const readId = `demo-read-${Date.now()}`;
      const aprId = `apr-demo-${Date.now()}`;
      const bashId = `demo-bash-${Date.now()}`;
      setTimeline((prev) => [
        ...prev,
        {
          id: `th-${Date.now()}`,
          kind: 'thinking',
          durationMs: 1120,
          content: `分析用户任务：「${text}」\n先读取核心模块确认当前状态，再请求执行验证命令。`,
        },
        {
          id: readId,
          toolCallId: readId,
          kind: 'tool',
          toolName: 'read',
          args: { path: 'pi-agent-core/src/main/java/com/pi/agent/loop/AgentLoop.java', offset: 140, limit: 40 },
          status: 'success',
          durationMs: 14,
          output: '140: private static void runLoop(...) {\n155:     while (true) { ... }',
        },
        ...(state.requireApproval
          ? [
              {
                id: bashId,
                toolCallId: bashId,
                kind: 'tool' as const,
                toolName: 'bash',
                args: { command: 'mvn -f pom.xml test' },
                status: 'waiting_approval' as const,
              },
              {
                id: `apr-${aprId}`,
                approvalId: aprId,
                toolCallId: bashId,
                kind: 'approval' as const,
                toolName: 'bash',
                args: { command: 'mvn -f pom.xml test' },
                status: 'pending' as const,
              },
            ]
          : [
              {
                id: `asst-${Date.now()}`,
                kind: 'assistant' as const,
                text: `已收到指令：**${text}**。\n\n当前处于本地交互演示模式；启动 \`--mode web\` 后端并点击左下角「连后端」后，即可实时驱动 \`pi-java\` 读写本地代码与模型流式输出。`,
              },
            ]),
      ]);
      setState((prev) => ({
        ...prev,
        isStreaming: false,
        estimatedTokens: prev.estimatedTokens + 920,
      }));
    }, 550);
  };

  const handleSwitchModel = async (modelId: string) => {
    const trimmed = modelId.trim();
    if (!trimmed) return;
    if (mode === 'demo') {
      setState((prev) => ({ ...prev, model: trimmed }));
      setModels((prev) => (prev.includes(trimmed) ? prev : [trimmed, ...prev]));
      setTimeline((prev) => [
        ...prev,
        {
          id: `model-${Date.now()}`,
          kind: 'system_note',
          badge: '/model',
          text: `已切换模型为 ${trimmed}`,
          tone: 'neutral',
        },
      ]);
      return;
    }
    try {
      const updated = await switchModelApi({ model: trimmed });
      setState((prev) => ({
        ...prev,
        model: updated.model,
        provider: updated.provider,
        baseUrl: updated.baseUrl,
        hasApiKey: updated.hasApiKey,
      }));
      if (updated.models?.length > 0) {
        setModels(updated.models);
      } else {
        setModels((prev) => (prev.includes(updated.model) ? prev : [updated.model, ...prev]));
      }
      setTimeline((prev) => [
        ...prev,
        {
          id: `model-${Date.now()}`,
          kind: 'system_note',
          badge: '/model',
          text: `已热切换模型为 ${updated.model}`,
          tone: 'neutral',
        },
      ]);
    } catch (e) {
      setTimeline((prev) => [
        ...prev,
        {
          id: `model-err-${Date.now()}`,
          kind: 'system_note',
          badge: '/model 失败',
          text: e instanceof Error ? e.message : String(e),
          tone: 'warn',
        },
      ]);
    }
  };

  const handleSaveSettings = async (payload: {
    baseUrl: string;
    apiKey: string;
    model: string;
    tavilyApiKey: string;
  }): Promise<string[]> => {
    if (mode === 'demo') {
      setState((prev) => ({
        ...prev,
        baseUrl: payload.baseUrl || prev.baseUrl,
        model: payload.model || prev.model,
        hasApiKey: Boolean(payload.apiKey) || prev.hasApiKey,
        webSearchEnabled: Boolean(payload.tavilyApiKey) || prev.webSearchEnabled,
      }));
      if (payload.model) {
        setModels((prev) => (prev.includes(payload.model) ? prev : [payload.model, ...prev]));
      }
      return models;
    }
    const updated = await switchModelApi({
      baseUrl: payload.baseUrl || undefined,
      apiKey: payload.apiKey || undefined,
      model: payload.model || undefined,
      tavilyApiKey: payload.tavilyApiKey || undefined,
    });
    setState((prev) => ({
      ...prev,
      model: updated.model,
      provider: updated.provider,
      baseUrl: updated.baseUrl,
      hasApiKey: updated.hasApiKey,
      webSearchEnabled: updated.webSearchEnabled,
    }));
    const nextModels = updated.models?.length > 0 ? updated.models : [updated.model];
    setModels(nextModels);
    setTimeline((prev) => [
      ...prev,
      {
        id: `cfg-${Date.now()}`,
        kind: 'system_note',
        badge: 'API 配置已更新',
        text: `模型=${updated.model} · 接口=${updated.baseUrl}${updated.webSearchEnabled ? ' · web_search 已启用' : ''}`,
        tone: 'neutral',
      },
    ]);
    return nextModels;
  };

  const handleQuestionAnswer = async (questionId: string, answer: string) => {
    setTimeline((prev) =>
      prev.map((it) =>
        it.kind === 'question' && it.questionId === questionId
          ? { ...it, status: 'answered', answer }
          : it
      )
    );
    if (mode === 'live') {
      await resolveQuestion(questionId, answer);
    }
  };

  const handleSend = async () => {
    const trimmed = input.trim();
    if (!trimmed) return;
    setInput('');
    if (textareaRef.current) {
      textareaRef.current.style.height = 'auto';
    }

    // Support /model <id> directly inside the Web UI composer
    if (trimmed === '/model' || trimmed.startsWith('/model ')) {
      const target = trimmed.slice(6).trim();
      if (!target) {
        setTimeline((prev) => [
          ...prev,
          {
            id: `model-info-${Date.now()}`,
            kind: 'system_note',
            badge: '/model',
            text: `当前模型：${state.model}。用法：输入 /model <模型ID> 或点击下方模型名切换。`,
            tone: 'neutral',
          },
        ]);
      } else {
        await handleSwitchModel(target);
      }
      return;
    }

    if (mode === 'demo') {
      handleDemoPrompt(trimmed);
      return;
    }

    setTimeline((prev) => [
      ...prev,
      { id: `u-${Date.now()}`, kind: 'user', text: trimmed, timestamp: Date.now() },
    ]);
    try {
      await sendPrompt(trimmed, state.isStreaming ? 'steer' : undefined);
    } catch (e) {
      setTimeline((prev) => [
        ...prev,
        {
          id: `err-${Date.now()}`,
          kind: 'system_note',
          badge: '发送失败',
          text: e instanceof Error ? e.message : String(e),
          tone: 'warn',
        },
      ]);
    }
  };

  const handleApprovalDecision = async (approvalId: string, approved: boolean) => {
    if (mode === 'demo') {
      handleDemoApproval(approvalId, approved);
      return;
    }
    await resolveApproval(approvalId, approved);
  };

  const handleNewSession = async () => {
    if (mode === 'demo') {
      setTimeline([]);
      setDiffs([]);
      setTerminalLogs([]);
      setState((prev) => ({ ...prev, sessionId: `demo-${Date.now()}`, estimatedTokens: 1200 }));
      return;
    }
    const fresh = await createNewSession();
    setState(fresh);
    setTimeline([]);
    setDiffs([]);
    setTerminalLogs([]);
    await refreshAuxiliaryPanels();
  };

  const handleSelectSession = async (s: SessionSummary) => {
    if (mode === 'demo') {
      setState((prev) => ({ ...prev, sessionId: s.id }));
      setTimeline(s.id === DEMO_STATE.sessionId ? DEMO_TIMELINE : [
        { id: `u-hist`, kind: 'user', text: s.title, timestamp: Date.now() },
        {
          id: `a-hist`,
          kind: 'assistant',
          text: `已切换到历史会话 **${s.title}**。在连接 \`--mode web\` 后端时，这里会从 \`.pi/sessions/${s.file}\` 完整重放树形 JSONL 对话历史。`,
        },
      ]);
      return;
    }
    const loaded = await switchSession(s.file);
    setState(loaded);
    setTimeline(buildTimelineFromMessages(loaded.messages, loaded.pendingApprovals));
    await refreshAuxiliaryPanels();
  };

  const handleSelectFile = async (path: string) => {
    if (mode === 'demo') {
      setSelectedFile({
        path,
        content:
          DEMO_FILE_PREVIEWS[path] ||
          `// ${path}\n// 连接 pi-java --mode web 后可在此实时预览本地文件全文。`,
      });
      return;
    }
    const res = await fetchFileContent(path);
    setSelectedFile(res);
  };

  const handleToggleApproval = async () => {
    const next = !state.requireApproval;
    setState((prev) => ({ ...prev, requireApproval: next }));
    if (mode === 'live') {
      await updateConfig(next);
    }
  };

  const handleCompact = async () => {
    if (compacting) return;
    setCompacting(true);
    try {
      if (mode === 'demo') {
        setState((prev) => ({ ...prev, estimatedTokens: Math.max(1800, Math.round(prev.estimatedTokens * 0.35)) }));
        setTimeline((prev) => [
          ...prev,
          {
            id: `cmp-demo-${Date.now()}`,
            kind: 'system_note',
            badge: '上下文压缩 · manual',
            text: '已将早期多轮对话浓缩为结构化摘要，并保留最近 4 条原始消息。',
            tone: 'neutral',
          },
        ]);
      } else {
        await triggerCompact();
        const fresh = await fetchState();
        setState(fresh);
      }
    } finally {
      setCompacting(false);
    }
  };

  const tokenRatio =
    state.contextWindow > 0 ? Math.min(100, Math.round((state.estimatedTokens / state.contextWindow) * 100)) : 0;

  return (
    <div className="h-screen w-screen flex bg-[#FAF9F5] text-[#1F1E1D] overflow-hidden">
      {/* Left Sidebar */}
      <Sidebar
        open={leftOpen}
        cwd={state.cwd}
        workspaces={
          mode === 'live'
            ? [{ name: state.cwd.split(/[\\/]/).filter(Boolean).pop() || 'workspace', path: state.cwd }]
            : DEMO_WORKSPACES
        }
        onSelectWorkspace={(path) => setState((prev) => ({ ...prev, cwd: path }))}
        sessions={sessions}
        activeSessionId={state.sessionId}
        onNewSession={handleNewSession}
        onSelectSession={handleSelectSession}
        memoryCount={memories.length}
        onOpenMemory={() => setMemoryModalOpen(true)}
        hasApiKey={Boolean(state.hasApiKey)}
        onOpenSettings={() => setSettingsModalOpen(true)}
        requireApproval={state.requireApproval}
        onToggleApproval={handleToggleApproval}
        mode={mode}
        onSwitchMode={(next) => {
          if (next === 'live') {
            connectLiveBackend();
          } else {
            eventSourceRef.current?.close();
            setMode('demo');
            setState(DEMO_STATE);
            setSessions(DEMO_SESSIONS);
            setTimeline(DEMO_TIMELINE);
            setDiffs(DEMO_DIFFS);
            setFileTree(DEMO_FILE_TREE);
            setTerminalLogs(DEMO_TERMINAL);
            setMemories(DEMO_MEMORIES);
          }
        }}
      />

      {/* Center Main Conversation & Execution Stream */}
      <main className="flex-1 min-w-0 h-full flex flex-col bg-[#FAF9F5]">
        {/* Quiet Top Bar */}
        <header className="h-12 px-4 border-b border-[#E5E2D9] flex items-center justify-between shrink-0">
          <div className="flex items-center gap-2.5 min-w-0">
            <button
              type="button"
              onClick={() => setLeftOpen((v) => !v)}
              title="折叠 / 展开左侧栏"
              className="p-1.5 rounded-[6px] text-[#6B6860] hover:text-[#1F1E1D] hover:bg-[#F0EEE6] transition-colors cursor-pointer"
            >
              <PanelLeft className="w-4 h-4" strokeWidth={1.5} />
            </button>
            <span className="font-serif text-[15px] font-semibold text-[#1F1E1D] truncate">
              pi-java
            </span>
            <span className="text-[#D5D1C5]">/</span>
            <span className="text-[12.5px] text-[#6B6860] truncate">
              {sessions.find((s) => s.id === state.sessionId)?.title || '新会话'}
            </span>
          </div>

          <div className="flex items-center gap-2">
            <div className="hidden sm:block">
              <ModelSwitcher
                currentModel={state.model}
                models={models}
                onSelectModel={handleSwitchModel}
                onRefreshModels={refreshModels}
                onOpenSettings={() => setSettingsModalOpen(true)}
                align="bottom"
              />
            </div>
            {!rightOpen && (
              <button
                type="button"
                onClick={() => setRightOpen(true)}
                title="展开右侧工作区"
                className="p-1.5 rounded-[6px] text-[#6B6860] hover:text-[#1F1E1D] hover:bg-[#F0EEE6] transition-colors cursor-pointer"
              >
                <PanelRightOpen className="w-4 h-4" strokeWidth={1.5} />
              </button>
            )}
          </div>
        </header>

        {/* Scrollable Editorial Stream */}
        <div className="flex-1 overflow-y-auto px-5 py-7">
          <div className="max-w-[760px] mx-auto space-y-4">
            {timeline.length === 0 && (
              <div className="py-20 text-center space-y-3">
                <h1 className="font-serif text-[26px] font-medium text-[#1F1E1D] tracking-tight m-0">
                  今天想一起完成什么？
                </h1>
                <p className="text-[13.5px] text-[#6B6860] max-w-md mx-auto leading-relaxed">
                  我可以直接阅读、编辑当前工作区代码、执行测试，并在涉及写入或命令行操作前向你请求确认。
                </p>
                <div className="pt-3 flex flex-wrap justify-center gap-2">
                  {[
                    '梳理 AgentLoop 两层循环的执行路径',
                    '运行 mvn test 检查当前所有模块状态',
                    '记住我偏好 Java 17 record 和极简依赖',
                  ].map((prompt) => (
                    <button
                      key={prompt}
                      type="button"
                      onClick={() => setInput(prompt)}
                      className="px-3 py-1.5 rounded-[8px] border border-[#E5E2D9] bg-[#F5F4EF] hover:border-[#D5D1C5] text-[12.5px] text-[#6B6860] hover:text-[#1F1E1D] transition-colors cursor-pointer"
                    >
                      {prompt}
                    </button>
                  ))}
                </div>
              </div>
            )}

            {timeline.map((item) => {
              if (item.kind === 'user') {
                return (
                  <div key={item.id} className="pt-2 flex justify-end">
                    <div className="max-w-[82%] rounded-[12px] bg-[#F0EEE6] border border-[#E5E2D9] px-4 py-2.5 text-[14px] leading-relaxed text-[#1F1E1D] whitespace-pre-wrap text-left">
                      {item.text}
                    </div>
                  </div>
                );
              }
              if (item.kind === 'thinking') {
                return <ThinkingBlock key={item.id} item={item} />;
              }
              if (item.kind === 'tool') {
                return <ToolCallCard key={item.id} item={item} />;
              }
              if (item.kind === 'approval') {
                return (
                  <ApprovalBar
                    key={item.id}
                    item={item}
                    onDecision={handleApprovalDecision}
                  />
                );
              }
              if (item.kind === 'question') {
                return (
                  <QuestionBar
                    key={item.id}
                    item={item}
                    onAnswer={handleQuestionAnswer}
                  />
                );
              }
              if (item.kind === 'system_note') {
                return <SystemNoteBar key={item.id} item={item} />;
              }
              if (item.kind === 'assistant') {
                return (
                  <div key={item.id} className="py-1">
                    {item.text && (
                      <MarkdownEditorial text={item.text} onPreviewHtml={openHtmlPreview} />
                    )}
                    {item.errorMessage && (
                      <div className="mt-2 px-3 py-2 rounded-[8px] border border-[#E8C5C1] bg-[#FCE8E6]/60 text-[12.5px] text-[#8C2D25] font-mono">
                        [error] {item.errorMessage}
                      </div>
                    )}
                    {item.stopReason === 'length' && (
                      <div className="mt-2 text-[12px] text-[#D97757]">
                        [输出达到 max_tokens 上限被截断]
                      </div>
                    )}
                  </div>
                );
              }
              return null;
            })}
            <div ref={scrollEndRef} />
          </div>
        </div>

        {/* Floating Bottom Composer */}
        <div className="px-5 pb-5 pt-2 shrink-0">
          {todos.length > 0 && (
            <div className="max-w-[760px] mx-auto mb-2 rounded-[9px] border border-[#E5E2D9] bg-[#F5F4EF] px-3 py-1.5">
              <button
                type="button"
                onClick={() => setTodoExpanded((v) => !v)}
                className="w-full flex items-center justify-between text-[12px] text-[#6B6860] hover:text-[#1F1E1D] cursor-pointer"
              >
                <span className="inline-flex items-center gap-1.5">
                  <ListChecks className="w-3.5 h-3.5 text-[#D97757]" strokeWidth={1.5} />
                  <span>任务清单</span>
                </span>
                <span className="font-mono text-[11px]">
                  {todos.filter((t) => t.status === 'completed').length} / {todos.length}
                </span>
              </button>
              {todoExpanded && (
                <ul className="mt-2 pt-2 border-t border-[#E5E2D9] space-y-1 text-[12px]">
                  {todos.map((t) => (
                    <li key={t.id} className="flex items-center gap-2 text-[#1F1E1D]">
                      {t.status === 'completed' ? (
                        <CheckCircle2 className="w-3.5 h-3.5 text-[#3D7A52] shrink-0" strokeWidth={1.5} />
                      ) : (
                        <Circle
                          className={`w-3.5 h-3.5 shrink-0 ${
                            t.status === 'in_progress' ? 'text-[#D97757]' : 'text-[#969187]'
                          }`}
                          strokeWidth={1.5}
                        />
                      )}
                      <span className={t.status === 'completed' ? 'line-through text-[#969187]' : ''}>
                        {t.content}
                      </span>
                    </li>
                  ))}
                </ul>
              )}
            </div>
          )}

          <div className="max-w-[760px] mx-auto rounded-[12px] bg-[#FFFFFF] border border-[#E5E2D9] focus-within:border-[#D97757] transition-colors">
            <textarea
              ref={textareaRef}
              rows={2}
              value={input}
              onChange={(e) => {
                setInput(e.target.value);
                e.target.style.height = 'auto';
                e.target.style.height = `${Math.min(180, e.target.scrollHeight)}px`;
              }}
              onKeyDown={(e) => {
                if (e.key === 'Enter' && !e.shiftKey) {
                  e.preventDefault();
                  handleSend();
                }
              }}
              placeholder={
                state.isStreaming
                  ? '运行中：输入插话纠偏指令 (Steer)，Enter 发送…'
                  : '向 pi-java 下达任务，Enter 发送，Shift + Enter 换行…'
              }
              className="w-full resize-none bg-transparent px-4 pt-3 pb-2 text-[14px] leading-relaxed text-[#1F1E1D] placeholder:text-[#969187] focus:outline-none"
            />

            {/* Composer Footer: Model + Context Token Bar + Send/Stop */}
            <div className="px-3.5 pb-2.5 pt-1 flex items-center justify-between gap-3">
              <div className="flex items-center gap-3 min-w-0">
                <ModelSwitcher
                  currentModel={state.model}
                  models={models}
                  onSelectModel={handleSwitchModel}
                  onRefreshModels={refreshModels}
                  onOpenSettings={() => setSettingsModalOpen(true)}
                  align="top"
                />

                {/* Context Token Progress Bar */}
                <div className="flex items-center gap-2" title="当前上下文 Token 估算占用">
                  <div className="w-20 h-[4px] rounded-full bg-[#EAE7DE] overflow-hidden">
                    <div
                      style={{ width: `${Math.max(2, tokenRatio)}%` }}
                      className={`h-full rounded-full transition-all ${
                        tokenRatio >= 75 ? 'bg-[#D97757]' : 'bg-[#969187]'
                      }`}
                    />
                  </div>
                  <span className="font-mono text-[11px] text-[#969187] whitespace-nowrap">
                    {formatTokens(state.estimatedTokens)} / {formatTokens(state.contextWindow)} ({tokenRatio}%)
                  </span>
                </div>

                <button
                  type="button"
                  onClick={handleCompact}
                  disabled={compacting}
                  title="手动压缩早期上下文 (/compact)"
                  className="hidden sm:inline-flex items-center gap-1 px-2 py-0.5 rounded-[6px] border border-[#E5E2D9] bg-[#F5F4EF] hover:border-[#D5D1C5] text-[11px] text-[#6B6860] hover:text-[#1F1E1D] transition-colors cursor-pointer disabled:opacity-50"
                >
                  <Minimize2 className="w-3 h-3" strokeWidth={1.5} />
                  <span>{compacting ? '压缩中' : '压缩'}</span>
                </button>
              </div>

              <div className="flex items-center gap-1.5 shrink-0">
                {state.isStreaming && (
                  <button
                    type="button"
                    onClick={() => (mode === 'live' ? abortRun() : setState((p) => ({ ...p, isStreaming: false })))}
                    title="停止当前执行"
                    className="h-8 px-2.5 rounded-[8px] border border-[#D5D1C5] bg-[#F5F4EF] hover:bg-[#EAE7DE] inline-flex items-center gap-1.5 text-[12px] text-[#1F1E1D] transition-colors cursor-pointer"
                  >
                    <Square className="w-3 h-3 fill-current" strokeWidth={1.5} />
                    <span>停止</span>
                  </button>
                )}
                <button
                  type="button"
                  onClick={handleSend}
                  disabled={!input.trim()}
                  title="发送"
                  className="w-8 h-8 rounded-[8px] bg-[#D97757] hover:bg-[#C66545] disabled:bg-[#E5E2D9] disabled:text-[#969187] text-white inline-flex items-center justify-center transition-colors cursor-pointer disabled:cursor-not-allowed"
                >
                  <ArrowUp className="w-4 h-4" strokeWidth={1.75} />
                </button>
              </div>
            </div>
          </div>
        </div>
      </main>

      {/* Right Resizable Workspace Panel */}
      <RightPanel
        open={rightOpen}
        width={rightWidth}
        activeTab={rightTab}
        onChangeTab={setRightTab}
        onCollapse={() => setRightOpen(false)}
        onStartResize={(e) => {
          resizingRef.current = { active: true, startX: e.clientX, startW: rightWidth };
          document.body.style.cursor = 'col-resize';
        }}
        htmlPreview={htmlPreview}
        onOpenHtmlPreview={openHtmlPreview}
        diffs={diffs}
        onRefreshDiff={refreshAuxiliaryPanels}
        fileTree={fileTree}
        selectedFile={selectedFile}
        onSelectFile={handleSelectFile}
        terminalLogs={terminalLogs}
        onClearTerminal={() => setTerminalLogs([])}
      />

      {/* Memory Viewer Modal */}
      <MemoryModal
        open={memoryModalOpen}
        onClose={() => setMemoryModalOpen(false)}
        memories={memories}
        projectDir={`${state.cwd}\\.pi\\memory`}
        sharedDir={state.sharedMemoryDir}
      />

      {/* API & Model Settings Modal */}
      <SettingsModal
        open={settingsModalOpen}
        onClose={() => setSettingsModalOpen(false)}
        currentModel={state.model}
        currentBaseUrl={state.baseUrl || ''}
        hasApiKey={Boolean(state.hasApiKey)}
        webSearchEnabled={Boolean(state.webSearchEnabled)}
        configFile={state.configFile}
        models={models}
        mode={mode}
        onSave={handleSaveSettings}
      />
    </div>
  );
}

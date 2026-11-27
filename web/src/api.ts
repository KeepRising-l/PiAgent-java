import {
  countDiffStats,
  DiffEntry,
  FileNode,
  MemoryItem,
  SessionSummary,
  TimelineItem,
  TodoItem,
  ToolCallItem,
  WorkspaceState,
} from './types';

export interface BackendStateResponse extends WorkspaceState {
  messages: RawMessage[];
  todos?: TodoItem[];
  pendingApprovals: Array<{
    approvalId: string;
    toolCallId: string;
    toolName: string;
    args: Record<string, unknown>;
  }>;
  pendingQuestions?: Array<{
    questionId: string;
    toolCallId: string;
    question: string;
    options: string[];
  }>;
}

export interface RawMessage {
  role: string;
  content?: Array<{
    type?: string;
    text?: string;
    thinking?: string;
    id?: string;
    name?: string;
    arguments?: Record<string, unknown>;
  }>;
  toolCallId?: string;
  toolName?: string;
  isError?: boolean;
  durationMs?: number;
  stopReason?: string;
  errorMessage?: string;
  details?: Record<string, unknown>;
  timestamp?: number;
}

export async function fetchState(): Promise<BackendStateResponse> {
  const res = await fetch('/api/state');
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

export async function fetchSessions(): Promise<{ sessions: SessionSummary[]; activeSessionId: string }> {
  const res = await fetch('/api/sessions');
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

export async function createNewSession(): Promise<BackendStateResponse> {
  const res = await fetch('/api/sessions/new', { method: 'POST' });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

export async function switchSession(file: string): Promise<BackendStateResponse> {
  const res = await fetch('/api/sessions/switch', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ file }),
  });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

export async function sendPrompt(message: string, streamingBehavior?: 'steer' | 'followUp'): Promise<void> {
  const res = await fetch('/api/prompt', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(streamingBehavior ? { message, streamingBehavior } : { message }),
  });
  if (!res.ok) {
    const err = await res.json().catch(() => ({}));
    throw new Error(err.error || `HTTP ${res.status}`);
  }
}

export async function abortRun(): Promise<void> {
  await fetch('/api/abort', { method: 'POST' });
}

export async function triggerCompact(): Promise<{ compacted: boolean; tokensBefore: number }> {
  const res = await fetch('/api/compact', { method: 'POST' });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

export async function resolveApproval(approvalId: string, approved: boolean): Promise<void> {
  await fetch(`/api/approvals/${encodeURIComponent(approvalId)}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ approved }),
  });
}

export async function resolveQuestion(questionId: string, answer: string): Promise<void> {
  await fetch(`/api/questions/${encodeURIComponent(questionId)}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ answer }),
  });
}

export async function fetchModels(): Promise<{ current: string; provider: string; baseUrl: string; models: string[] }> {
  const res = await fetch('/api/models');
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

export async function switchModelApi(payload: {
  model?: string;
  baseUrl?: string;
  apiKey?: string;
  tavilyApiKey?: string;
  provider?: string;
}): Promise<{
  model: string;
  provider: string;
  baseUrl: string;
  hasApiKey: boolean;
  webSearchEnabled: boolean;
  models: string[];
}> {
  const res = await fetch('/api/model', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
  });
  if (!res.ok) {
    const err = await res.json().catch(() => ({}));
    throw new Error(err.error || `HTTP ${res.status}`);
  }
  return res.json();
}

export async function updateConfig(requireApproval: boolean): Promise<void> {
  await fetch('/api/config', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ requireApproval }),
  });
}

export async function fetchFiles(): Promise<{ cwd: string; tree: FileNode[] }> {
  const res = await fetch('/api/files');
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

export async function fetchFileContent(path: string): Promise<{ path: string; content: string }> {
  const res = await fetch(`/api/file?path=${encodeURIComponent(path)}`);
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

export async function fetchDiffs(): Promise<{
  gitDiff: string;
  toolDiffs: Array<{ toolCallId: string; toolName: string; path: string; diff: string }>;
}> {
  const res = await fetch('/api/diff');
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

export async function fetchMemories(): Promise<{
  projectDir: string;
  sharedDir: string;
  memories: MemoryItem[];
}> {
  const res = await fetch('/api/memories');
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

export function parseGitDiffToEntries(
  gitDiff: string,
  toolDiffs: Array<{ toolCallId: string; toolName: string; path: string; diff: string }>
): DiffEntry[] {
  const out: DiffEntry[] = [];
  if (gitDiff && gitDiff.trim()) {
    const chunks = gitDiff.split(/^diff --git /m).filter(Boolean);
    chunks.forEach((chunk, idx) => {
      const firstLine = chunk.split('\n')[0] || '';
      const match = firstLine.match(/b\/(.+)$/);
      const path = match ? match[1].trim() : `change-${idx + 1}`;
      const body = 'diff --git ' + chunk.trim();
      out.push({
        id: `git-${idx}-${path}`,
        path,
        toolName: 'git',
        diff: body,
        ...countDiffStats(body),
      });
    });
  }
  for (const td of toolDiffs) {
    if (!out.some((d) => d.path === td.path)) {
      out.push({
        id: `tool-${td.toolCallId}`,
        path: td.path,
        toolName: td.toolName,
        diff: td.diff,
        ...countDiffStats(td.diff),
      });
    }
  }
  return out;
}

export function buildTimelineFromMessages(
  messages: RawMessage[],
  pendingApprovals: BackendStateResponse['pendingApprovals'] = [],
  pendingQuestions: NonNullable<BackendStateResponse['pendingQuestions']> = []
): TimelineItem[] {
  const items: TimelineItem[] = [];
  const toolIndexById = new Map<string, number>();

  messages.forEach((msg, idx) => {
    if (msg.role === 'system') return;

    if (msg.role === 'user') {
      const text = (msg.content || [])
        .filter((b) => b.type === 'text' && b.text)
        .map((b) => b.text)
        .join('');
      if (text.startsWith('[Compaction Summary]')) {
        items.push({
          id: `note-compact-${idx}`,
          kind: 'system_note',
          badge: '上下文压缩摘要',
          text: text.replace('[Compaction Summary]', '').trim(),
          tone: 'neutral',
        });
      } else {
        items.push({
          id: `user-${idx}`,
          kind: 'user',
          text,
          timestamp: msg.timestamp || Date.now(),
        });
      }
      return;
    }

    if (msg.role === 'assistant') {
      const blocks = msg.content || [];
      let thinkingText = '';
      let replyText = '';
      const calls: Array<{ id: string; name: string; arguments: Record<string, unknown> }> = [];

      for (const b of blocks) {
        if (b.type === 'thinking' && b.thinking) thinkingText += b.thinking;
        else if (b.type === 'text' && b.text) replyText += b.text;
        else if (b.type === 'toolCall' && b.id && b.name) {
          calls.push({ id: b.id, name: b.name, arguments: b.arguments || {} });
        }
      }

      if (thinkingText.trim()) {
        items.push({
          id: `think-${idx}`,
          kind: 'thinking',
          content: thinkingText,
          durationMs: msg.durationMs || 800,
        });
      }

      for (const call of calls) {
        const toolItem: ToolCallItem = {
          id: `tool-${call.id}`,
          toolCallId: call.id,
          kind: 'tool',
          toolName: call.name,
          args: call.arguments,
          status: 'success',
        };
        toolIndexById.set(call.id, items.length);
        items.push(toolItem);
      }

      if (replyText.trim() || msg.errorMessage) {
        items.push({
          id: `asst-${idx}`,
          kind: 'assistant',
          text: replyText,
          stopReason: msg.stopReason,
          errorMessage: msg.errorMessage,
        });
      }
      return;
    }

    if (msg.role === 'toolResult' && msg.toolCallId) {
      const output = (msg.content || [])
        .filter((b) => b.type === 'text' && b.text)
        .map((b) => b.text)
        .join('\n');
      const existingIdx = toolIndexById.get(msg.toolCallId);
      const diff = typeof msg.details?.diff === 'string' ? msg.details.diff : undefined;
      if (existingIdx !== undefined) {
        const existing = items[existingIdx] as ToolCallItem;
        items[existingIdx] = {
          ...existing,
          output,
          diff,
          durationMs: msg.durationMs,
          status: msg.isError ? 'error' : 'success',
        };
      }
    }
  });

  for (const apr of pendingApprovals) {
    items.push({
      id: `apr-${apr.approvalId}`,
      approvalId: apr.approvalId,
      toolCallId: apr.toolCallId,
      kind: 'approval',
      toolName: apr.toolName,
      args: apr.args,
      status: 'pending',
    });
  }

  for (const q of pendingQuestions) {
    items.push({
      id: `q-${q.questionId}`,
      questionId: q.questionId,
      toolCallId: q.toolCallId,
      kind: 'question',
      question: q.question,
      options: q.options || [],
      status: 'pending',
    });
  }

  return items;
}

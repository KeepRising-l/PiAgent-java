export type ToolStatus = 'running' | 'success' | 'error' | 'waiting_approval' | 'denied';

export interface ThinkingItem {
  id: string;
  kind: 'thinking';
  content: string;
  durationMs: number;
  streaming?: boolean;
}

export interface ToolCallItem {
  id: string;
  toolCallId: string;
  kind: 'tool';
  toolName: string;
  args: Record<string, unknown>;
  output?: string;
  diff?: string;
  status: ToolStatus;
  durationMs?: number;
}

export interface ApprovalItem {
  id: string;
  approvalId: string;
  toolCallId: string;
  kind: 'approval';
  toolName: string;
  args: Record<string, unknown>;
  status: 'pending' | 'approved' | 'denied';
}

export interface UserMessageItem {
  id: string;
  kind: 'user';
  text: string;
  timestamp: number;
}

export interface AssistantMessageItem {
  id: string;
  kind: 'assistant';
  text: string;
  streaming?: boolean;
  stopReason?: string;
  errorMessage?: string;
}

export interface SystemNoteItem {
  id: string;
  kind: 'system_note';
  badge: string;
  text: string;
  tone: 'neutral' | 'warn';
}

export type TimelineItem =
  | UserMessageItem
  | ThinkingItem
  | ToolCallItem
  | ApprovalItem
  | AssistantMessageItem
  | SystemNoteItem;

export interface SessionSummary {
  id: string;
  file: string;
  title: string;
  updatedAt: string;
  messageCount: number;
}

export interface FileNode {
  name: string;
  path: string;
  type: 'dir' | 'file';
  children?: FileNode[];
}

export interface DiffEntry {
  id: string;
  path: string;
  toolName: string;
  diff: string;
  additions: number;
  deletions: number;
}

export interface TerminalEntry {
  id: string;
  command: string;
  output: string;
  status: 'running' | 'success' | 'error';
  durationMs?: number;
  timestamp: string;
}

export interface MemoryItem {
  id: string;
  scope: 'project' | 'shared';
  type: string;
  title: string;
  tags: string[];
  updatedAt: string;
  content: string;
}

export interface WorkspaceState {
  sessionId: string;
  cwd: string;
  model: string;
  provider: string;
  contextWindow: number;
  estimatedTokens: number;
  thinkingLevel: string;
  isStreaming: boolean;
  requireApproval: boolean;
  memoryCount: number;
  sharedMemoryDir: string | null;
}

export function summarizeToolAction(toolName: string, args: Record<string, unknown>): string {
  const path = typeof args.path === 'string' ? args.path : '';
  const cmd = typeof args.command === 'string' ? args.command : '';
  const id = typeof args.id === 'string' ? args.id : '';
  const query = typeof args.query === 'string' ? args.query : '';

  switch (toolName) {
    case 'read':
      return path ? `Read ${path}` : 'Read file';
    case 'edit':
      return path ? `Edit ${path}` : 'Edit file';
    case 'write':
      return path ? `Write ${path}` : 'Write file';
    case 'bash':
      return cmd ? `Exec ${cmd.length > 56 ? cmd.slice(0, 56) + '…' : cmd}` : 'Exec command';
    case 'memory_save':
      return id ? `Memory save ${id}` : 'Memory save';
    case 'memory_read':
      return id ? `Memory read ${id}` : 'Memory read';
    case 'memory_search':
      return query ? `Memory search "${query}"` : 'Memory search';
    case 'memory_delete':
      return id ? `Memory delete ${id}` : 'Memory delete';
    default:
      return toolName;
  }
}

export function countDiffStats(diff: string): { additions: number; deletions: number } {
  let additions = 0;
  let deletions = 0;
  for (const line of diff.split('\n')) {
    if (line.startsWith('+') && !line.startsWith('+++')) additions++;
    else if (line.startsWith('-') && !line.startsWith('---')) deletions++;
  }
  return { additions, deletions };
}

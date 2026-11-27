import React, { useState } from 'react';
import {
  Bookmark,
  ChevronDown,
  FolderGit2,
  MessageSquare,
  Plus,
  ShieldCheck,
  ShieldOff,
  SlidersHorizontal,
} from 'lucide-react';
import { SessionSummary } from '../types';

interface SidebarProps {
  open: boolean;
  cwd: string;
  workspaces: Array<{ name: string; path: string }>;
  onSelectWorkspace: (path: string) => void;
  sessions: SessionSummary[];
  activeSessionId: string;
  onNewSession: () => void;
  onSelectSession: (session: SessionSummary) => void;
  memoryCount: number;
  onOpenMemory: () => void;
  hasApiKey: boolean;
  onOpenSettings: () => void;
  requireApproval: boolean;
  onToggleApproval: () => void;
  mode: 'live' | 'demo';
  onSwitchMode: (mode: 'live' | 'demo') => void;
}

function formatShortTime(iso: string): string {
  try {
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return '';
    return d.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' });
  } catch {
    return '';
  }
}

export const Sidebar: React.FC<SidebarProps> = ({
  open,
  cwd,
  workspaces,
  onSelectWorkspace,
  sessions,
  activeSessionId,
  onNewSession,
  onSelectSession,
  memoryCount,
  onOpenMemory,
  hasApiKey,
  onOpenSettings,
  requireApproval,
  onToggleApproval,
  mode,
  onSwitchMode,
}) => {
  const [wsOpen, setWsOpen] = useState(false);

  if (!open) return null;

  const projectName = cwd.split(/[\\/]/).filter(Boolean).pop() || 'workspace';

  return (
    <aside className="w-[240px] shrink-0 h-full bg-[#F0EEE6] border-r border-[#E5E2D9] flex flex-col select-none">
      {/* Workspace switcher */}
      <div className="px-3 pt-3 pb-2 border-b border-[#E5E2D9] relative">
        <button
          type="button"
          onClick={() => setWsOpen((v) => !v)}
          className="w-full flex items-center justify-between px-2.5 py-2 rounded-[8px] hover:bg-[#E7E4DA] transition-colors text-left cursor-pointer"
        >
          <div className="flex items-center gap-2 min-w-0">
            <FolderGit2 className="w-4 h-4 text-[#6B6860] shrink-0" strokeWidth={1.5} />
            <div className="min-w-0">
              <div className="text-[13px] font-medium text-[#1F1E1D] truncate">{projectName}</div>
              <div className="text-[11px] font-mono text-[#6B6860] truncate">{cwd}</div>
            </div>
          </div>
          <ChevronDown
            className={`w-3.5 h-3.5 text-[#6B6860] shrink-0 transition-transform ${wsOpen ? 'rotate-180' : ''}`}
            strokeWidth={1.5}
          />
        </button>

        {wsOpen && (
          <div className="absolute left-3 right-3 top-[62px] z-20 rounded-[8px] bg-[#FAF9F5] border border-[#E5E2D9] py-1">
            <div className="px-2.5 py-1 text-[10.5px] uppercase tracking-wider text-[#969187]">
              工作区目录
            </div>
            {workspaces.map((ws) => {
              const active = ws.path === cwd;
              return (
                <button
                  key={ws.path}
                  type="button"
                  onClick={() => {
                    onSelectWorkspace(ws.path);
                    setWsOpen(false);
                  }}
                  className={`w-full text-left px-2.5 py-1.5 text-[12px] flex flex-col hover:bg-[#F0EEE6] cursor-pointer ${
                    active ? 'text-[#D97757] font-medium' : 'text-[#1F1E1D]'
                  }`}
                >
                  <span className="truncate">{ws.name}</span>
                  <span className="text-[10.5px] font-mono text-[#6B6860] truncate">{ws.path}</span>
                </button>
              );
            })}
          </div>
        )}

        {/* New Task button */}
        <button
          type="button"
          onClick={onNewSession}
          className="mt-2 w-full flex items-center justify-center gap-1.5 px-3 py-1.5 rounded-[8px] bg-[#FAF9F5] border border-[#E5E2D9] hover:border-[#D5D1C5] text-[12.5px] font-medium text-[#1F1E1D] transition-colors cursor-pointer"
        >
          <Plus className="w-3.5 h-3.5 text-[#D97757]" strokeWidth={1.75} />
          <span>新建任务</span>
        </button>
      </div>

      {/* Historical Sessions */}
      <div className="flex-1 overflow-y-auto px-2 py-2.5">
        <div className="px-2 pb-1.5 text-[11px] font-medium text-[#969187] tracking-wide">
          历史会话
        </div>
        {sessions.length === 0 ? (
          <div className="px-2 py-6 text-[12px] text-[#969187] text-center">
            暂无持久化会话
          </div>
        ) : (
          <ul className="space-y-0.5">
            {sessions.map((s) => {
              const active = s.id === activeSessionId;
              return (
                <li key={s.id}>
                  <button
                    type="button"
                    onClick={() => onSelectSession(s)}
                    className={`w-full text-left px-2.5 py-2 rounded-[7px] flex items-start gap-2 transition-colors relative cursor-pointer ${
                      active
                        ? 'bg-[#FAF9F5] text-[#1F1E1D] border border-[#E5E2D9]'
                        : 'text-[#6B6860] hover:bg-[#E8E5DC] hover:text-[#1F1E1D] border border-transparent'
                    }`}
                  >
                    {active && (
                      <span className="absolute left-0 top-2 bottom-2 w-[2px] rounded-r bg-[#D97757]" />
                    )}
                    <MessageSquare
                      className={`w-3.5 h-3.5 mt-0.5 shrink-0 ${active ? 'text-[#D97757]' : 'text-[#969187]'}`}
                      strokeWidth={1.5}
                    />
                    <div className="min-w-0 flex-1">
                      <div className="text-[12.5px] leading-snug truncate">{s.title}</div>
                      <div className="mt-0.5 flex items-center gap-2 text-[10.5px] text-[#969187]">
                        <span>{s.messageCount} 条消息</span>
                        {s.updatedAt && <span>· {formatShortTime(s.updatedAt)}</span>}
                      </div>
                    </div>
                  </button>
                </li>
              );
            })}
          </ul>
        )}
      </div>

      {/* Bottom Controls */}
      <div className="p-2.5 border-t border-[#E5E2D9] space-y-1.5">
        <button
          type="button"
          onClick={onOpenSettings}
          className="w-full flex items-center justify-between px-2.5 py-1.5 rounded-[7px] hover:bg-[#E7E4DA] text-[12px] text-[#6B6860] hover:text-[#1F1E1D] transition-colors cursor-pointer"
        >
          <span className="inline-flex items-center gap-2">
            <SlidersHorizontal className="w-3.5 h-3.5" strokeWidth={1.5} />
            <span>API 与模型设置</span>
          </span>
          <span className={`text-[11px] ${hasApiKey ? 'text-[#3D7A52]' : 'text-[#D97757]'}`}>
            {hasApiKey ? '已配 Key' : '去配置'}
          </span>
        </button>

        <button
          type="button"
          onClick={onOpenMemory}
          className="w-full flex items-center justify-between px-2.5 py-1.5 rounded-[7px] hover:bg-[#E7E4DA] text-[12px] text-[#6B6860] hover:text-[#1F1E1D] transition-colors cursor-pointer"
        >
          <span className="inline-flex items-center gap-2">
            <Bookmark className="w-3.5 h-3.5" strokeWidth={1.5} />
            <span>长期记忆</span>
          </span>
          <span className="font-mono text-[11px] px-1.5 py-0.5 rounded bg-[#FAF9F5] border border-[#E5E2D9] text-[#6B6860]">
            {memoryCount}
          </span>
        </button>

        <button
          type="button"
          onClick={onToggleApproval}
          className="w-full flex items-center justify-between px-2.5 py-1.5 rounded-[7px] hover:bg-[#E7E4DA] text-[12px] text-[#6B6860] hover:text-[#1F1E1D] transition-colors cursor-pointer"
        >
          <span className="inline-flex items-center gap-2">
            {requireApproval ? (
              <ShieldCheck className="w-3.5 h-3.5 text-[#D97757]" strokeWidth={1.5} />
            ) : (
              <ShieldOff className="w-3.5 h-3.5 text-[#969187]" strokeWidth={1.5} />
            )}
            <span>高危操作审批</span>
          </span>
          <span className={`text-[11px] ${requireApproval ? 'text-[#D97757] font-medium' : 'text-[#969187]'}`}>
            {requireApproval ? '开启' : '关闭'}
          </span>
        </button>

        <div className="pt-1 flex items-center justify-between px-2 text-[11px] text-[#6B6860]">
          <span className="inline-flex items-center gap-1.5">
            <span
              className={`w-1.5 h-1.5 rounded-full ${
                mode === 'live' ? 'bg-[#3D7A52]' : 'bg-[#D97757]'
              }`}
            />
            <span>{mode === 'live' ? '已连接 pi-java' : '本地交互演示'}</span>
          </span>
          <button
            type="button"
            onClick={() => onSwitchMode(mode === 'live' ? 'demo' : 'live')}
            className="text-[11px] text-[#6B6860] hover:text-[#1F1E1D] underline underline-offset-2 cursor-pointer"
          >
            {mode === 'live' ? '切演示' : '连后端'}
          </button>
        </div>
      </div>
    </aside>
  );
};

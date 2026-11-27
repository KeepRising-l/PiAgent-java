import React, { useState } from 'react';
import {
  Bookmark,
  ChevronRight,
  FilePenLine,
  FileSearch,
  FileText,
  Globe,
  HelpCircle,
  Info,
  ListChecks,
  Search,
  ShieldAlert,
  Terminal,
  Wrench,
} from 'lucide-react';
import {
  ApprovalItem,
  QuestionItem,
  summarizeToolAction,
  SystemNoteItem,
  ThinkingItem,
  ToolCallItem,
} from '../types';

function formatDuration(ms?: number): string {
  if (ms === undefined || ms === null) return '';
  if (ms < 1000) return `${ms}ms`;
  return `${(ms / 1000).toFixed(1)}s`;
}

export const ThinkingBlock: React.FC<{ item: ThinkingItem }> = ({ item }) => {
  const [expanded, setExpanded] = useState(false);

  return (
    <div className="my-2 pl-3 border-l-2 border-[#D8D4C9]">
      <button
        type="button"
        onClick={() => setExpanded((v) => !v)}
        className="inline-flex items-center gap-1.5 text-[12px] text-[#6B6860] hover:text-[#1F1E1D] transition-colors cursor-pointer"
      >
        <ChevronRight
          className={`w-3.5 h-3.5 transition-transform ${expanded ? 'rotate-90' : ''}`}
          strokeWidth={1.5}
        />
        <span>{item.streaming ? '正在思考…' : '思考过程'}</span>
        {!item.streaming && item.durationMs > 0 && (
          <span className="font-mono text-[11px] text-[#969187]">· {formatDuration(item.durationMs)}</span>
        )}
      </button>

      {expanded && (
        <div className="mt-1.5 text-[12.5px] leading-[1.65] text-[#6B6860] whitespace-pre-wrap font-sans">
          {item.content}
        </div>
      )}
    </div>
  );
};

function ToolIcon({ name }: { name: string }) {
  const cls = 'w-3.5 h-3.5 text-[#6B6860] shrink-0';
  if (name === 'read') return <FileText className={cls} strokeWidth={1.5} />;
  if (name === 'edit' || name === 'write') return <FilePenLine className={cls} strokeWidth={1.5} />;
  if (name === 'glob') return <FileSearch className={cls} strokeWidth={1.5} />;
  if (name === 'grep') return <Search className={cls} strokeWidth={1.5} />;
  if (name === 'web_fetch' || name === 'web_search') return <Globe className={cls} strokeWidth={1.5} />;
  if (name === 'todo_write') return <ListChecks className={cls} strokeWidth={1.5} />;
  if (name === 'ask_user') return <HelpCircle className={cls} strokeWidth={1.5} />;
  if (name === 'bash') return <Terminal className={cls} strokeWidth={1.5} />;
  if (name.startsWith('memory_')) return <Bookmark className={cls} strokeWidth={1.5} />;
  return <Wrench className={cls} strokeWidth={1.5} />;
}

function StatusDot({ status }: { status: ToolCallItem['status'] }) {
  if (status === 'running' || status === 'waiting_approval') {
    return (
      <span
        title={status === 'waiting_approval' ? '等待审批' : '运行中'}
        className="w-2 h-2 rounded-full bg-[#D97757] animate-quiet-pulse shrink-0"
      />
    );
  }
  if (status === 'success') {
    return <span title="成功" className="w-2 h-2 rounded-full bg-[#3D7A52] shrink-0" />;
  }
  return <span title="失败或已拒绝" className="w-2 h-2 rounded-full bg-[#B84A39] shrink-0" />;
}

export const ToolCallCard: React.FC<{ item: ToolCallItem }> = ({ item }) => {
  const [expanded, setExpanded] = useState(false);
  const summary = summarizeToolAction(item.toolName, item.args);

  return (
    <div className="my-1.5 rounded-[8px] border border-[#E5E2D9] bg-[#F5F4EF] overflow-hidden">
      <button
        type="button"
        onClick={() => setExpanded((v) => !v)}
        className="w-full px-3 py-2 flex items-center justify-between gap-3 text-left hover:bg-[#EFECE4] transition-colors cursor-pointer"
      >
        <div className="flex items-center gap-2 min-w-0">
          <ToolIcon name={item.toolName} />
          <span className="font-mono text-[12.5px] text-[#1F1E1D] truncate">{summary}</span>
        </div>
        <div className="flex items-center gap-2.5 shrink-0">
          {item.status === 'waiting_approval' && (
            <span className="text-[11px] text-[#D97757]">待审批</span>
          )}
          {item.status === 'denied' && <span className="text-[11px] text-[#B84A39]">已拒绝</span>}
          {item.durationMs !== undefined && item.status !== 'running' && (
            <span className="font-mono text-[11px] text-[#969187]">{formatDuration(item.durationMs)}</span>
          )}
          <StatusDot status={item.status} />
          <ChevronRight
            className={`w-3.5 h-3.5 text-[#969187] transition-transform ${expanded ? 'rotate-90' : ''}`}
            strokeWidth={1.5}
          />
        </div>
      </button>

      {expanded && (
        <div className="border-t border-[#E5E2D9] bg-[#FAF9F5] px-3 py-2.5 space-y-2.5 text-[12px]">
          <div>
            <div className="text-[10.5px] uppercase tracking-wider text-[#969187] mb-1">入参</div>
            <pre className="p-2 rounded-[6px] bg-[#F5F4EF] border border-[#E5E2D9] font-mono text-[11.5px] text-[#1F1E1D] overflow-x-auto m-0 leading-relaxed">
              {JSON.stringify(item.args, null, 2)}
            </pre>
          </div>
          {item.output !== undefined && (
            <div>
              <div className="text-[10.5px] uppercase tracking-wider text-[#969187] mb-1">
                {item.status === 'error' ? '错误输出' : '执行结果'}
              </div>
              <pre
                className={`p-2 rounded-[6px] border font-mono text-[11.5px] overflow-x-auto max-h-60 m-0 leading-relaxed whitespace-pre-wrap ${
                  item.status === 'error'
                    ? 'bg-[#FCE8E6]/60 border-[#E8C5C1] text-[#8C2D25]'
                    : 'bg-[#F5F4EF] border-[#E5E2D9] text-[#1F1E1D]'
                }`}
              >
                {item.output || '(empty output)'}
              </pre>
            </div>
          )}
        </div>
      )}
    </div>
  );
};

export const ApprovalBar: React.FC<{
  item: ApprovalItem;
  onDecision: (approvalId: string, approved: boolean) => void;
}> = ({ item, onDecision }) => {
  const actionLabel =
    item.toolName === 'bash'
      ? '请求执行 Shell 命令'
      : item.toolName === 'write'
      ? '请求写入文件'
      : item.toolName === 'edit'
      ? '请求修改文件'
      : `请求执行高危操作 (${item.toolName})`;

  const detail =
    typeof item.args.command === 'string'
      ? item.args.command
      : typeof item.args.path === 'string'
      ? item.args.path
      : typeof item.args.id === 'string'
      ? item.args.id
      : JSON.stringify(item.args);

  if (item.status !== 'pending') {
    return (
      <div className="my-1.5 px-3 py-1.5 rounded-[8px] border border-[#E5E2D9] bg-[#F5F4EF]/70 flex items-center justify-between text-[12px] text-[#6B6860]">
        <span className="inline-flex items-center gap-2 min-w-0">
          <ShieldAlert className="w-3.5 h-3.5 shrink-0 text-[#969187]" strokeWidth={1.5} />
          <span className="truncate font-mono">{detail}</span>
        </span>
        <span className={item.status === 'approved' ? 'text-[#3D7A52] shrink-0' : 'text-[#B84A39] shrink-0'}>
          {item.status === 'approved' ? '已允许' : '已拒绝'}
        </span>
      </div>
    );
  }

  return (
    <div className="my-2 px-3.5 py-2.5 rounded-[8px] border border-[#E5E2D9] bg-[#F5F4EF] flex flex-wrap items-center justify-between gap-3">
      <div className="flex items-start gap-2.5 min-w-0 flex-1">
        <ShieldAlert className="w-4 h-4 text-[#D97757] mt-0.5 shrink-0" strokeWidth={1.5} />
        <div className="min-w-0">
          <div className="text-[12.5px] font-medium text-[#1F1E1D]">{actionLabel}</div>
          <div className="mt-0.5 font-mono text-[12px] text-[#6B6860] break-all">{detail}</div>
        </div>
      </div>

      <div className="flex items-center gap-2 shrink-0">
        <button
          type="button"
          onClick={() => onDecision(item.approvalId, false)}
          className="px-3 py-1 rounded-[7px] border border-[#D5D1C5] bg-[#FAF9F5] hover:bg-[#EFECE4] text-[12.5px] font-medium text-[#1F1E1D] transition-colors cursor-pointer"
        >
          拒绝
        </button>
        <button
          type="button"
          onClick={() => onDecision(item.approvalId, true)}
          className="px-3.5 py-1 rounded-[7px] bg-[#D97757] hover:bg-[#C66545] text-[12.5px] font-medium text-white transition-colors cursor-pointer"
        >
          允许
        </button>
      </div>
    </div>
  );
};

export const QuestionBar: React.FC<{
  item: QuestionItem;
  onAnswer: (questionId: string, answer: string) => void;
}> = ({ item, onAnswer }) => {
  const [customText, setCustomText] = useState('');

  if (item.status === 'answered') {
    return (
      <div className="my-1.5 px-3 py-1.5 rounded-[8px] border border-[#E5E2D9] bg-[#F5F4EF]/70 flex items-center justify-between gap-2 text-[12px] text-[#6B6860]">
        <span className="inline-flex items-center gap-2 min-w-0">
          <HelpCircle className="w-3.5 h-3.5 shrink-0 text-[#969187]" strokeWidth={1.5} />
          <span className="truncate">{item.question}</span>
        </span>
        <span className="text-[#1F1E1D] font-medium shrink-0">已回复：{item.answer}</span>
      </div>
    );
  }

  const submitCustom = () => {
    const trimmed = customText.trim();
    if (!trimmed) return;
    onAnswer(item.questionId, trimmed);
    setCustomText('');
  };

  return (
    <div className="my-2 px-3.5 py-3 rounded-[8px] border border-[#E5E2D9] bg-[#F5F4EF] space-y-2.5">
      <div className="flex items-start gap-2">
        <HelpCircle className="w-4 h-4 text-[#D97757] mt-0.5 shrink-0" strokeWidth={1.5} />
        <div className="text-[13px] font-medium text-[#1F1E1D] leading-snug">{item.question}</div>
      </div>

      {item.options.length > 0 && (
        <div className="flex flex-wrap gap-2 pl-6">
          {item.options.map((opt) => (
            <button
              key={opt}
              type="button"
              onClick={() => onAnswer(item.questionId, opt)}
              className="px-3 py-1 rounded-[7px] border border-[#D5D1C5] bg-[#FAF9F5] hover:border-[#D97757] hover:text-[#D97757] text-[12.5px] text-[#1F1E1D] transition-colors cursor-pointer"
            >
              {opt}
            </button>
          ))}
        </div>
      )}

      <div className="pl-6 flex items-center gap-2">
        <input
          type="text"
          value={customText}
          onChange={(e) => setCustomText(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter') {
              e.preventDefault();
              submitCustom();
            }
          }}
          placeholder="或输入自定义回复后回车…"
          className="flex-1 px-2.5 py-1 rounded-[7px] border border-[#E5E2D9] bg-[#FFFFFF] text-[12.5px] text-[#1F1E1D] placeholder:text-[#969187] focus:outline-none focus:border-[#D97757]"
        />
        <button
          type="button"
          onClick={submitCustom}
          disabled={!customText.trim()}
          className="px-3 py-1 rounded-[7px] bg-[#D97757] hover:bg-[#C66545] disabled:bg-[#E5E2D9] disabled:text-[#969187] text-[12px] font-medium text-white transition-colors cursor-pointer disabled:cursor-not-allowed"
        >
          确认回复
        </button>
      </div>
    </div>
  );
};

export const SystemNoteBar: React.FC<{ item: SystemNoteItem }> = ({ item }) => {
  return (
    <div className="my-2 px-3 py-2 rounded-[8px] border border-[#E5E2D9] bg-[#F5F4EF] flex items-start gap-2 text-[12px] text-[#6B6860]">
      <Info
        className={`w-3.5 h-3.5 mt-0.5 shrink-0 ${item.tone === 'warn' ? 'text-[#D97757]' : 'text-[#969187]'}`}
        strokeWidth={1.5}
      />
      <div className="min-w-0 leading-relaxed">
        <span className="font-medium text-[#1F1E1D] mr-1.5">[{item.badge}]</span>
        <span className="whitespace-pre-wrap">{item.text}</span>
      </div>
    </div>
  );
};

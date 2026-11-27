import React from 'react';
import { Bookmark, X } from 'lucide-react';
import { MemoryItem } from '../types';

interface MemoryModalProps {
  open: boolean;
  onClose: () => void;
  memories: MemoryItem[];
  projectDir: string;
  sharedDir: string | null;
}

export const MemoryModal: React.FC<MemoryModalProps> = ({
  open,
  onClose,
  memories,
  projectDir,
  sharedDir,
}) => {
  if (!open) return null;

  return (
    <div
      className="fixed inset-0 z-50 bg-[#1F1E1D]/25 flex items-center justify-center p-4"
      onClick={onClose}
    >
      <div
        className="w-full max-w-2xl max-h-[80vh] rounded-xl bg-[#FAF9F5] border border-[#E5E2D9] flex flex-col overflow-hidden"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="px-5 py-3.5 border-b border-[#E5E2D9] flex items-center justify-between">
          <div className="flex items-center gap-2">
            <Bookmark className="w-4 h-4 text-[#D97757]" strokeWidth={1.5} />
            <h2 className="font-serif text-[16px] font-semibold text-[#1F1E1D] m-0">
              持久化长期记忆
            </h2>
          </div>
          <button
            type="button"
            onClick={onClose}
            className="p-1 rounded-[6px] text-[#6B6860] hover:text-[#1F1E1D] hover:bg-[#F0EEE6] cursor-pointer"
          >
            <X className="w-4 h-4" strokeWidth={1.5} />
          </button>
        </div>

        <div className="px-5 py-2.5 border-b border-[#E5E2D9] bg-[#F5F4EF] text-[11.5px] font-mono text-[#6B6860] space-y-0.5">
          <div>project: {projectDir}</div>
          <div>shared:  {sharedDir || '(未配置 --memory-dir)'}</div>
        </div>

        <div className="flex-1 overflow-y-auto p-5 space-y-3">
          {memories.length === 0 ? (
            <div className="py-10 text-center text-[13px] text-[#969187]">
              暂无记忆。你可以在对话中要求 Agent 调用 memory_save 记住偏好或项目规范。
            </div>
          ) : (
            memories.map((m) => (
              <div
                key={`${m.scope}-${m.id}`}
                className="rounded-[8px] border border-[#E5E2D9] bg-[#F5F4EF] p-3.5 space-y-1.5"
              >
                <div className="flex items-center justify-between gap-2">
                  <div className="flex items-center gap-2 min-w-0">
                    <span className="font-mono text-[11px] px-1.5 py-0.5 rounded bg-[#FAF9F5] border border-[#E5E2D9] text-[#6B6860]">
                      {m.scope}:{m.id}
                    </span>
                    <span className="text-[13px] font-medium text-[#1F1E1D] truncate">{m.title}</span>
                  </div>
                  <span className="text-[11px] text-[#969187] shrink-0">{m.type}</span>
                </div>
                <p className="text-[13px] leading-relaxed text-[#6B6860] m-0 whitespace-pre-wrap">
                  {m.content}
                </p>
                {m.tags.length > 0 && (
                  <div className="flex flex-wrap gap-1 pt-1">
                    {m.tags.map((t) => (
                      <span
                        key={t}
                        className="font-mono text-[10.5px] px-1.5 py-0.5 rounded bg-[#FAF9F5] border border-[#E5E2D9] text-[#6B6860]"
                      >
                        #{t}
                      </span>
                    ))}
                  </div>
                )}
              </div>
            ))
          )}
        </div>
      </div>
    </div>
  );
};

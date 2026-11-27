import React, { useState } from 'react';
import { Check, ChevronDown, RefreshCw, SlidersHorizontal } from 'lucide-react';

interface ModelSwitcherProps {
  currentModel: string;
  models: string[];
  onSelectModel: (modelId: string) => void;
  onRefreshModels: () => void;
  onOpenSettings: () => void;
  align?: 'top' | 'bottom';
}

export const ModelSwitcher: React.FC<ModelSwitcherProps> = ({
  currentModel,
  models,
  onSelectModel,
  onRefreshModels,
  onOpenSettings,
  align = 'top',
}) => {
  const [open, setOpen] = useState(false);
  const [customId, setCustomId] = useState('');

  const applyCustom = () => {
    const trimmed = customId.trim();
    if (!trimmed) return;
    onSelectModel(trimmed);
    setCustomId('');
    setOpen(false);
  };

  return (
    <div className="relative">
      <button
        type="button"
        onClick={() => {
          const next = !open;
          setOpen(next);
          if (next) onRefreshModels();
        }}
        title="切换模型 (/model)"
        className="inline-flex items-center gap-1.5 px-2 py-0.5 rounded-[6px] border border-[#E5E2D9] bg-[#F5F4EF] hover:border-[#D5D1C5] font-mono text-[11px] text-[#6B6860] hover:text-[#1F1E1D] transition-colors cursor-pointer max-w-[210px]"
      >
        <span className="truncate">{currentModel}</span>
        <ChevronDown className="w-3 h-3 shrink-0" strokeWidth={1.5} />
      </button>

      {open && (
        <>
          <div className="fixed inset-0 z-30" onClick={() => setOpen(false)} />
          <div
            className={`absolute ${
              align === 'top' ? 'bottom-full mb-2 left-0' : 'top-full mt-1.5 right-0'
            } z-40 w-72 rounded-[10px] bg-[#FAF9F5] border border-[#E5E2D9] p-2 space-y-2`}
          >
            <div className="flex items-center justify-between px-1.5 pt-0.5 text-[11px] text-[#969187]">
              <span>切换模型 (/model)</span>
              <button
                type="button"
                onClick={onRefreshModels}
                className="inline-flex items-center gap-1 hover:text-[#1F1E1D] cursor-pointer"
              >
                <RefreshCw className="w-3 h-3" strokeWidth={1.5} />
                <span>刷新</span>
              </button>
            </div>

            <div className="max-h-48 overflow-y-auto space-y-0.5">
              {models.map((m) => {
                const active = m === currentModel;
                return (
                  <button
                    key={m}
                    type="button"
                    onClick={() => {
                      onSelectModel(m);
                      setOpen(false);
                    }}
                    className={`w-full text-left px-2 py-1.5 rounded-[6px] flex items-center justify-between gap-2 font-mono text-[11.5px] transition-colors cursor-pointer ${
                      active
                        ? 'bg-[#F0EEE6] text-[#D97757] font-medium'
                        : 'text-[#1F1E1D] hover:bg-[#F0EEE6]'
                    }`}
                  >
                    <span className="truncate">{m}</span>
                    {active && <Check className="w-3.5 h-3.5 shrink-0 text-[#D97757]" strokeWidth={1.75} />}
                  </button>
                );
              })}
            </div>

            <div className="pt-1.5 border-t border-[#E5E2D9] flex items-center gap-1.5">
              <input
                type="text"
                value={customId}
                onChange={(e) => setCustomId(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') {
                    e.preventDefault();
                    applyCustom();
                  }
                }}
                placeholder="输入自定义模型 ID…"
                className="flex-1 px-2 py-1 rounded-[6px] border border-[#E5E2D9] bg-[#FFFFFF] font-mono text-[11.5px] text-[#1F1E1D] placeholder:text-[#969187] focus:outline-none focus:border-[#D97757]"
              />
              <button
                type="button"
                onClick={applyCustom}
                disabled={!customId.trim()}
                className="px-2.5 py-1 rounded-[6px] bg-[#D97757] hover:bg-[#C66545] disabled:bg-[#E5E2D9] disabled:text-[#969187] text-[11.5px] font-medium text-white cursor-pointer disabled:cursor-not-allowed"
              >
                切换
              </button>
            </div>

            <button
              type="button"
              onClick={() => {
                setOpen(false);
                onOpenSettings();
              }}
              className="w-full px-2 py-1.5 rounded-[6px] hover:bg-[#F0EEE6] flex items-center gap-1.5 text-[11.5px] text-[#6B6860] hover:text-[#1F1E1D] transition-colors cursor-pointer"
            >
              <SlidersHorizontal className="w-3 h-3" strokeWidth={1.5} />
              <span>配置 API Key / Base URL…</span>
            </button>
          </div>
        </>
      )}
    </div>
  );
};

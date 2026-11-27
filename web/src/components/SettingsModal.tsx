import React, { useEffect, useState } from 'react';
import { Eye, EyeOff, SlidersHorizontal, X } from 'lucide-react';

interface SettingsModalProps {
  open: boolean;
  onClose: () => void;
  currentModel: string;
  currentBaseUrl: string;
  hasApiKey: boolean;
  webSearchEnabled: boolean;
  configFile?: string;
  models: string[];
  mode: 'live' | 'demo';
  onSave: (payload: { baseUrl: string; apiKey: string; model: string; tavilyApiKey: string }) => Promise<string[]>;
}

const PRESETS = [
  {
    label: '本地中转 (3425)',
    baseUrl: 'http://127.0.0.1:3425/v1',
    model: 'workbuddy-ai/deepseek-v4.1-flash-sg',
  },
  {
    label: 'OpenAI 官方',
    baseUrl: 'https://api.openai.com/v1',
    model: 'gpt-4o-mini',
  },
  {
    label: 'DeepSeek 官方',
    baseUrl: 'https://api.deepseek.com/v1',
    model: 'deepseek-chat',
  },
];

export const SettingsModal: React.FC<SettingsModalProps> = ({
  open,
  onClose,
  currentModel,
  currentBaseUrl,
  hasApiKey,
  webSearchEnabled,
  configFile,
  models,
  mode,
  onSave,
}) => {
  const [baseUrl, setBaseUrl] = useState(currentBaseUrl || 'https://api.openai.com/v1');
  const [apiKey, setApiKey] = useState('');
  const [tavilyApiKey, setTavilyApiKey] = useState('');
  const [model, setModel] = useState(currentModel || 'gpt-4o-mini');
  const [showKey, setShowKey] = useState(false);
  const [saving, setSaving] = useState(false);
  const [statusMsg, setStatusMsg] = useState<string | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  useEffect(() => {
    if (open) {
      setBaseUrl(currentBaseUrl || 'https://api.openai.com/v1');
      setModel(currentModel || 'gpt-4o-mini');
      setApiKey('');
      setTavilyApiKey('');
      setStatusMsg(null);
      setErrorMsg(null);
    }
  }, [open, currentBaseUrl, currentModel]);

  if (!open) return null;

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setSaving(true);
    setErrorMsg(null);
    setStatusMsg(null);
    try {
      await onSave({
        baseUrl: baseUrl.trim(),
        apiKey: apiKey.trim(),
        model: model.trim(),
        tavilyApiKey: tavilyApiKey.trim(),
      });
      setApiKey('');
      setTavilyApiKey('');
      onClose();
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  };

  return (
    <div
      className="fixed inset-0 z-50 bg-[#1F1E1D]/25 flex items-center justify-center p-4"
      onClick={onClose}
    >
      <div
        className="w-full max-w-lg rounded-xl bg-[#FAF9F5] border border-[#E5E2D9] flex flex-col overflow-hidden"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="px-5 py-3.5 border-b border-[#E5E2D9] flex items-center justify-between">
          <div className="flex items-center gap-2">
            <SlidersHorizontal className="w-4 h-4 text-[#D97757]" strokeWidth={1.5} />
            <h2 className="font-serif text-[16px] font-semibold text-[#1F1E1D] m-0">
              API 与模型设置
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

        <form onSubmit={handleSubmit} className="p-5 space-y-4">
          {/* Quick Presets */}
          <div>
            <div className="text-[11.5px] text-[#6B6860] mb-1.5">快速填充预设</div>
            <div className="flex flex-wrap gap-1.5">
              {PRESETS.map((p) => (
                <button
                  key={p.label}
                  type="button"
                  onClick={() => {
                    setBaseUrl(p.baseUrl);
                    setModel(p.model);
                  }}
                  className="px-2.5 py-1 rounded-[7px] border border-[#E5E2D9] bg-[#F5F4EF] hover:border-[#D97757] text-[11.5px] text-[#1F1E1D] transition-colors cursor-pointer"
                >
                  {p.label}
                </button>
              ))}
            </div>
          </div>

          {/* Base URL */}
          <div>
            <label className="block text-[12px] font-medium text-[#1F1E1D] mb-1">
              Base URL（OpenAI 兼容接口地址）
            </label>
            <input
              type="text"
              value={baseUrl}
              onChange={(e) => setBaseUrl(e.target.value)}
              placeholder="http://127.0.0.1:3425/v1"
              className="w-full px-3 py-2 rounded-[8px] border border-[#E5E2D9] bg-[#FFFFFF] font-mono text-[12.5px] text-[#1F1E1D] placeholder:text-[#969187] focus:outline-none focus:border-[#D97757]"
            />
          </div>

          {/* API Key */}
          <div>
            <div className="flex items-center justify-between mb-1">
              <label className="text-[12px] font-medium text-[#1F1E1D]">API Key</label>
              <span className={`text-[11px] ${hasApiKey ? 'text-[#3D7A52]' : 'text-[#969187]'}`}>
                {hasApiKey ? '后端已配置密钥（留空保持不变）' : '后端暂未配置密钥'}
              </span>
            </div>
            <div className="relative">
              <input
                type={showKey ? 'text' : 'password'}
                value={apiKey}
                onChange={(e) => setApiKey(e.target.value)}
                placeholder={hasApiKey ? '••••••••••••••••（输入新 Key 将覆盖）' : 'sk-...'}
                className="w-full pl-3 pr-9 py-2 rounded-[8px] border border-[#E5E2D9] bg-[#FFFFFF] font-mono text-[12.5px] text-[#1F1E1D] placeholder:text-[#969187] focus:outline-none focus:border-[#D97757]"
              />
              <button
                type="button"
                onClick={() => setShowKey((v) => !v)}
                className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[#6B6860] hover:text-[#1F1E1D] cursor-pointer"
                title={showKey ? '隐藏' : '显示'}
              >
                {showKey ? <EyeOff className="w-4 h-4" strokeWidth={1.5} /> : <Eye className="w-4 h-4" strokeWidth={1.5} />}
              </button>
            </div>
          </div>

          {/* Model ID */}
          <div>
            <label className="block text-[12px] font-medium text-[#1F1E1D] mb-1">
              Model ID
            </label>
            <input
              type="text"
              value={model}
              onChange={(e) => setModel(e.target.value)}
              placeholder="workbuddy-ai/deepseek-v4.1-flash-sg"
              className="w-full px-3 py-2 rounded-[8px] border border-[#E5E2D9] bg-[#FFFFFF] font-mono text-[12.5px] text-[#1F1E1D] placeholder:text-[#969187] focus:outline-none focus:border-[#D97757]"
            />
            {models.length > 0 && (
              <div className="mt-1.5 flex flex-wrap gap-1.5 max-h-24 overflow-y-auto">
                {models.map((m) => (
                  <button
                    key={m}
                    type="button"
                    onClick={() => setModel(m)}
                    className={`px-2 py-0.5 rounded-[6px] border font-mono text-[11px] cursor-pointer transition-colors ${
                      model === m
                        ? 'border-[#D97757] bg-[#F0EEE6] text-[#D97757]'
                        : 'border-[#E5E2D9] bg-[#F5F4EF] text-[#6B6860] hover:text-[#1F1E1D]'
                    }`}
                  >
                    {m}
                  </button>
                ))}
              </div>
            )}
          </div>

          {/* Tavily Search API Key */}
          <div>
            <div className="flex items-center justify-between mb-1">
              <label className="text-[12px] font-medium text-[#1F1E1D]">
                Tavily Search Key（联网搜索 `web_search`）
              </label>
              <span className={`text-[11px] ${webSearchEnabled ? 'text-[#3D7A52]' : 'text-[#969187]'}`}>
                {webSearchEnabled ? 'web_search 已启用' : '未配置（工具自动隐藏）'}
              </span>
            </div>
            <input
              type="password"
              value={tavilyApiKey}
              onChange={(e) => setTavilyApiKey(e.target.value)}
              placeholder={webSearchEnabled ? '••••••••（已启用，输入新 Key 将覆盖）' : 'tvly-...（可选，填完立刻挂载 web_search）'}
              className="w-full px-3 py-2 rounded-[8px] border border-[#E5E2D9] bg-[#FFFFFF] font-mono text-[12.5px] text-[#1F1E1D] placeholder:text-[#969187] focus:outline-none focus:border-[#D97757]"
            />
          </div>

          <div className="text-[11px] font-mono text-[#6B6860] truncate">
            持久化路径：{configFile || '~/.pi/config.json'}
          </div>

          {errorMsg && (
            <div className="px-3 py-2 rounded-[8px] border border-[#E8C5C1] bg-[#FCE8E6]/60 text-[12px] text-[#8C2D25]">
              {errorMsg}
            </div>
          )}
          {statusMsg && (
            <div className="px-3 py-2 rounded-[8px] border border-[#E5E2D9] bg-[#E6F4EA]/70 text-[12px] text-[#1D5631]">
              {statusMsg}
            </div>
          )}

          <div className="pt-1 flex items-center justify-end gap-2">
            <button
              type="button"
              onClick={onClose}
              className="px-3.5 py-1.5 rounded-[8px] border border-[#D5D1C5] bg-[#FAF9F5] hover:bg-[#EFECE4] text-[12.5px] text-[#1F1E1D] cursor-pointer"
            >
              关闭
            </button>
            <button
              type="submit"
              disabled={saving || !model.trim()}
              className="px-4 py-1.5 rounded-[8px] bg-[#D97757] hover:bg-[#C66545] disabled:bg-[#E5E2D9] disabled:text-[#969187] text-[12.5px] font-medium text-white cursor-pointer disabled:cursor-not-allowed"
            >
              {saving ? '应用中…' : '保存并应用'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
};

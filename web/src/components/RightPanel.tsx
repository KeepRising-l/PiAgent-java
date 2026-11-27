import React, { useState } from 'react';
import {
  ChevronRight,
  Code2,
  ExternalLink,
  Eye,
  FileCode2,
  Folder,
  FolderOpen,
  GitCompare,
  PanelRightClose,
  RefreshCw,
  Terminal,
  Trash2,
} from 'lucide-react';
import { DiffEntry, FileNode, TerminalEntry } from '../types';

export type RightTab = 'preview' | 'diff' | 'files' | 'terminal';

export interface HtmlPreviewState {
  title: string;
  html: string;
  sourcePath?: string;
  updatedAt: number;
}

interface RightPanelProps {
  open: boolean;
  width: number;
  activeTab: RightTab;
  onChangeTab: (tab: RightTab) => void;
  onCollapse: () => void;
  onStartResize: (e: React.MouseEvent) => void;
  htmlPreview: HtmlPreviewState | null;
  onOpenHtmlPreview: (html: string, title: string, sourcePath?: string) => void;
  diffs: DiffEntry[];
  onRefreshDiff: () => void;
  fileTree: FileNode[];
  selectedFile: { path: string; content: string } | null;
  onSelectFile: (path: string) => void;
  terminalLogs: TerminalEntry[];
  onClearTerminal: () => void;
}

function UnifiedDiffView({ diff }: { diff: string }) {
  const lines = diff.split('\n');
  return (
    <div className="font-mono text-[11.5px] leading-[1.6] overflow-x-auto">
      {lines.map((line, idx) => {
        let cls = 'text-[#1F1E1D] px-3';
        if (line.startsWith('+') && !line.startsWith('+++')) {
          cls = 'bg-[#E6F4EA] text-[#1D5631] px-3';
        } else if (line.startsWith('-') && !line.startsWith('---')) {
          cls = 'bg-[#FCE8E6] text-[#8C2D25] px-3';
        } else if (line.startsWith('@@') || line.startsWith('diff --git')) {
          cls = 'bg-[#F0EEE6] text-[#6B6860] px-3 py-0.5';
        }
        return (
          <div key={idx} className={`${cls} whitespace-pre`}>
            {line || ' '}
          </div>
        );
      })}
    </div>
  );
}

function TreeBranch({
  nodes,
  depth,
  selectedPath,
  onSelectFile,
}: {
  nodes: FileNode[];
  depth: number;
  selectedPath?: string;
  onSelectFile: (path: string) => void;
}) {
  const [openDirs, setOpenDirs] = useState<Record<string, boolean>>({
    'pi-ai': true,
    'pi-agent-core': true,
    'pi-coding-agent': true,
  });

  const toggle = (path: string) =>
    setOpenDirs((prev) => ({ ...prev, [path]: !(prev[path] ?? depth === 0) }));

  return (
    <ul className="space-y-0.5">
      {nodes.map((node) => {
        const isDir = node.type === 'dir';
        const isOpen = openDirs[node.path] ?? depth === 0;
        const isSelected = selectedPath === node.path;

        return (
          <li key={node.path}>
            <button
              type="button"
              onClick={() => (isDir ? toggle(node.path) : onSelectFile(node.path))}
              style={{ paddingLeft: `${8 + depth * 14}px` }}
              className={`w-full text-left pr-2.5 py-1.5 rounded-[6px] flex items-center gap-1.5 text-[12px] transition-colors cursor-pointer ${
                isSelected
                  ? 'bg-[#FAF9F5] text-[#D97757] border border-[#E5E2D9] font-medium'
                  : 'text-[#1F1E1D] hover:bg-[#EBE8DF] border border-transparent'
              }`}
            >
              {isDir ? (
                <>
                  <ChevronRight
                    className={`w-3 h-3 text-[#969187] shrink-0 transition-transform ${isOpen ? 'rotate-90' : ''}`}
                    strokeWidth={1.5}
                  />
                  {isOpen ? (
                    <FolderOpen className="w-3.5 h-3.5 text-[#6B6860] shrink-0" strokeWidth={1.5} />
                  ) : (
                    <Folder className="w-3.5 h-3.5 text-[#6B6860] shrink-0" strokeWidth={1.5} />
                  )}
                </>
              ) : (
                <>
                  <span className="w-3 shrink-0" />
                  <FileCode2 className="w-3.5 h-3.5 text-[#6B6860] shrink-0" strokeWidth={1.5} />
                </>
              )}
              <span className="font-mono text-[11.5px] truncate">{node.name}</span>
            </button>
            {isDir && isOpen && node.children && node.children.length > 0 && (
              <TreeBranch
                nodes={node.children}
                depth={depth + 1}
                selectedPath={selectedPath}
                onSelectFile={onSelectFile}
              />
            )}
          </li>
        );
      })}
    </ul>
  );
}

export const RightPanel: React.FC<RightPanelProps> = ({
  open,
  width,
  activeTab,
  onChangeTab,
  onCollapse,
  onStartResize,
  htmlPreview,
  onOpenHtmlPreview,
  diffs,
  onRefreshDiff,
  fileTree,
  selectedFile,
  onSelectFile,
  terminalLogs,
  onClearTerminal,
}) => {
  const [previewView, setPreviewView] = useState<'rendered' | 'source'>('rendered');

  if (!open) return null;

  const tabs: Array<{ id: RightTab; label: string; icon: React.ReactNode; count?: number }> = [
    ...(htmlPreview
      ? [
          {
            id: 'preview' as const,
            label: '网页预览',
            icon: <Eye className="w-3.5 h-3.5" strokeWidth={1.5} />,
          },
        ]
      : []),
    {
      id: 'diff',
      label: 'Diff 变更审查',
      icon: <GitCompare className="w-3.5 h-3.5" strokeWidth={1.5} />,
      count: diffs.length,
    },
    {
      id: 'files',
      label: '文件树',
      icon: <Folder className="w-3.5 h-3.5" strokeWidth={1.5} />,
    },
    {
      id: 'terminal',
      label: '终端日志',
      icon: <Terminal className="w-3.5 h-3.5" strokeWidth={1.5} />,
      count: terminalLogs.length,
    },
  ];

  const openPreviewInNewTab = () => {
    if (!htmlPreview) return;
    const blob = new Blob([htmlPreview.html], { type: 'text/html;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    window.open(url, '_blank', 'noopener,noreferrer');
    setTimeout(() => URL.revokeObjectURL(url), 10000);
  };

  return (
    <section
      style={{ width: `${width}px` }}
      className="shrink-0 h-full bg-[#F5F4EF] border-l border-[#E5E2D9] flex flex-col relative select-none"
    >
      {/* Drag resize handle */}
      <div
        onMouseDown={onStartResize}
        title="拖拽调整宽度"
        className="absolute left-0 top-0 bottom-0 w-1.5 -ml-[3px] cursor-col-resize hover:bg-[#D97757]/40 transition-colors z-10"
      />

      {/* Tab header */}
      <div className="h-12 px-2 border-b border-[#E5E2D9] flex items-center justify-between gap-1 shrink-0">
        <div className="flex items-center h-full gap-0.5 overflow-x-auto">
          {tabs.map((tab) => {
            const active = activeTab === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                onClick={() => onChangeTab(tab.id)}
                className={`h-full px-2.5 inline-flex items-center gap-1.5 text-[12px] border-b-2 transition-colors whitespace-nowrap cursor-pointer ${
                  active
                    ? 'border-[#D97757] text-[#1F1E1D] font-medium'
                    : 'border-transparent text-[#6B6860] hover:text-[#1F1E1D]'
                }`}
              >
                {tab.icon}
                <span>{tab.label}</span>
                {tab.count !== undefined && tab.count > 0 && (
                  <span className="font-mono text-[10.5px] px-1.5 rounded bg-[#EAE7DE] text-[#6B6860]">
                    {tab.count}
                  </span>
                )}
              </button>
            );
          })}
        </div>

        <button
          type="button"
          onClick={onCollapse}
          title="收起右侧面板"
          className="p-1.5 rounded-[6px] text-[#6B6860] hover:text-[#1F1E1D] hover:bg-[#EAE7DE] transition-colors cursor-pointer"
        >
          <PanelRightClose className="w-4 h-4" strokeWidth={1.5} />
        </button>
      </div>

      {/* Tab Body */}
      <div className="flex-1 overflow-y-auto select-text">
        {activeTab === 'preview' && htmlPreview && (
          <div className="h-full flex flex-col bg-[#FAF9F5]">
            <div className="px-3 py-2 border-b border-[#E5E2D9] bg-[#F5F4EF] flex items-center justify-between gap-2 shrink-0">
              <div className="min-w-0">
                <div className="text-[12px] font-medium text-[#1F1E1D] truncate">
                  {htmlPreview.title}
                </div>
                {htmlPreview.sourcePath && (
                  <div className="font-mono text-[10.5px] text-[#6B6860] truncate">
                    {htmlPreview.sourcePath}
                  </div>
                )}
              </div>
              <div className="flex items-center gap-1 shrink-0">
                <button
                  type="button"
                  onClick={() => setPreviewView((v) => (v === 'rendered' ? 'source' : 'rendered'))}
                  className="inline-flex items-center gap-1 px-2 py-1 rounded-[6px] border border-[#E5E2D9] bg-[#FAF9F5] hover:border-[#D5D1C5] text-[11px] text-[#6B6860] hover:text-[#1F1E1D] cursor-pointer"
                >
                  {previewView === 'rendered' ? (
                    <>
                      <Code2 className="w-3 h-3" strokeWidth={1.5} />
                      <span>源码</span>
                    </>
                  ) : (
                    <>
                      <Eye className="w-3 h-3" strokeWidth={1.5} />
                      <span>画面</span>
                    </>
                  )}
                </button>
                <button
                  type="button"
                  onClick={openPreviewInNewTab}
                  title="在新标签页打开"
                  className="p-1.5 rounded-[6px] border border-[#E5E2D9] bg-[#FAF9F5] hover:border-[#D5D1C5] text-[#6B6860] hover:text-[#1F1E1D] cursor-pointer"
                >
                  <ExternalLink className="w-3 h-3" strokeWidth={1.5} />
                </button>
              </div>
            </div>

            {previewView === 'rendered' ? (
              <iframe
                key={htmlPreview.updatedAt}
                title={htmlPreview.title}
                srcDoc={htmlPreview.html}
                sandbox="allow-scripts allow-forms allow-modals allow-popups"
                className="flex-1 w-full border-0 bg-white"
              />
            ) : (
              <pre className="flex-1 p-3 overflow-auto font-mono text-[11.5px] leading-[1.6] text-[#1F1E1D] bg-[#FAF9F5] m-0">
                {htmlPreview.html}
              </pre>
            )}
          </div>
        )}

        {activeTab === 'diff' && (
          <div className="p-3 space-y-3">
            <div className="flex items-center justify-between text-[11.5px] text-[#6B6860]">
              <span>当前工作区变更</span>
              <button
                type="button"
                onClick={onRefreshDiff}
                className="inline-flex items-center gap-1 hover:text-[#1F1E1D] cursor-pointer"
              >
                <RefreshCw className="w-3 h-3" strokeWidth={1.5} />
                <span>刷新</span>
              </button>
            </div>

            {diffs.length === 0 ? (
              <div className="py-12 text-center text-[12.5px] text-[#969187]">
                暂无未提交或工具产生的代码 Diff
              </div>
            ) : (
              diffs.map((d) => (
                <div
                  key={d.id}
                  className="rounded-[8px] border border-[#E5E2D9] bg-[#FAF9F5] overflow-hidden"
                >
                  <div className="px-3 py-2 border-b border-[#E5E2D9] flex items-center justify-between gap-2 bg-[#F0EEE6]/60">
                    <span className="font-mono text-[11.5px] text-[#1F1E1D] truncate">{d.path}</span>
                    <div className="flex items-center gap-1.5 font-mono text-[11px] shrink-0">
                      <span className="px-1.5 py-0.5 rounded bg-[#E6F4EA] text-[#1D5631]">
                        +{d.additions}
                      </span>
                      <span className="px-1.5 py-0.5 rounded bg-[#FCE8E6] text-[#8C2D25]">
                        -{d.deletions}
                      </span>
                    </div>
                  </div>
                  <div className="py-1.5">
                    <UnifiedDiffView diff={d.diff} />
                  </div>
                </div>
              ))
            )}
          </div>
        )}

        {activeTab === 'files' && (
          <div className="h-full flex flex-col">
            <div className="p-2.5 overflow-y-auto flex-1">
              {fileTree.length === 0 ? (
                <div className="py-10 text-center text-[12.5px] text-[#969187]">工作区目录为空</div>
              ) : (
                <TreeBranch
                  nodes={fileTree}
                  depth={0}
                  selectedPath={selectedFile?.path}
                  onSelectFile={onSelectFile}
                />
              )}
            </div>
            {selectedFile && (
              <div className="h-[46%] border-t border-[#E5E2D9] bg-[#FAF9F5] flex flex-col">
                <div className="px-3 py-1.5 border-b border-[#E5E2D9] bg-[#F0EEE6]/70 flex items-center justify-between gap-2">
                  <span className="font-mono text-[11px] text-[#6B6860] truncate">
                    {selectedFile.path}
                  </span>
                  {/\.(html?|htm)$/i.test(selectedFile.path) && (
                    <button
                      type="button"
                      onClick={() =>
                        onOpenHtmlPreview(
                          selectedFile.content,
                          selectedFile.path.split('/').pop() || 'HTML 预览',
                          selectedFile.path
                        )
                      }
                      className="inline-flex items-center gap-1 px-2 py-0.5 rounded-[5px] bg-[#D97757] hover:bg-[#C66545] text-[11px] text-white shrink-0 cursor-pointer"
                    >
                      <Eye className="w-3 h-3" strokeWidth={1.5} />
                      <span>预览</span>
                    </button>
                  )}
                </div>
                <pre className="flex-1 p-3 overflow-auto font-mono text-[11.5px] leading-[1.6] text-[#1F1E1D] m-0">
                  {selectedFile.content}
                </pre>
              </div>
            )}
          </div>
        )}

        {activeTab === 'terminal' && (
          <div className="p-3 space-y-2.5">
            <div className="flex items-center justify-between text-[11.5px] text-[#6B6860]">
              <span>命令执行与内核日志</span>
              {terminalLogs.length > 0 && (
                <button
                  type="button"
                  onClick={onClearTerminal}
                  className="inline-flex items-center gap-1 hover:text-[#1F1E1D] cursor-pointer"
                >
                  <Trash2 className="w-3 h-3" strokeWidth={1.5} />
                  <span>清空</span>
                </button>
              )}
            </div>

            {terminalLogs.length === 0 ? (
              <div className="py-12 text-center text-[12.5px] text-[#969187]">
                暂无终端执行记录
              </div>
            ) : (
              terminalLogs.map((log) => (
                <div
                  key={log.id}
                  className="rounded-[8px] border border-[#E5E2D9] bg-[#FAF9F5] overflow-hidden"
                >
                  <div className="px-3 py-1.5 border-b border-[#E5E2D9] bg-[#F0EEE6]/60 flex items-center justify-between gap-2">
                    <span className="font-mono text-[11.5px] text-[#1F1E1D] truncate">
                      $ {log.command}
                    </span>
                    <div className="flex items-center gap-2 shrink-0 text-[10.5px] font-mono text-[#6B6860]">
                      {log.durationMs !== undefined && <span>{log.durationMs}ms</span>}
                      <span
                        className={`w-1.5 h-1.5 rounded-full ${
                          log.status === 'running'
                            ? 'bg-[#D97757] animate-quiet-pulse'
                            : log.status === 'success'
                            ? 'bg-[#3D7A52]'
                            : 'bg-[#B84A39]'
                        }`}
                      />
                    </div>
                  </div>
                  <pre className="p-2.5 font-mono text-[11.5px] leading-[1.55] text-[#1F1E1D] whitespace-pre-wrap overflow-x-auto max-h-60 m-0">
                    {log.output || '(running...)'}
                  </pre>
                </div>
              ))
            )}
          </div>
        )}
      </div>
    </section>
  );
};

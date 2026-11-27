import React, { useState } from 'react';
import { Check, Copy, Eye } from 'lucide-react';

interface MarkdownEditorialProps {
  text: string;
  onPreviewHtml?: (html: string, title: string) => void;
}

interface ParsedBlock {
  type: 'code' | 'prose';
  lang?: string;
  content: string;
}

export function extractLatestHtmlBlock(raw: string): string | null {
  const regex = /```(?:html|htm)\s*\n([\s\S]*?)```/gi;
  let lastHtml: string | null = null;
  let match: RegExpExecArray | null;
  while ((match = regex.exec(raw)) !== null) {
    const body = match[1]?.trim();
    if (body) lastHtml = body;
  }
  return lastHtml;
}

function splitCodeBlocks(raw: string): ParsedBlock[] {
  const blocks: ParsedBlock[] = [];
  const regex = /```([a-zA-Z0-9_-]*)\n([\s\S]*?)```/g;
  let lastIndex = 0;
  let match: RegExpExecArray | null;
  while ((match = regex.exec(raw)) !== null) {
    if (match.index > lastIndex) {
      blocks.push({ type: 'prose', content: raw.slice(lastIndex, match.index) });
    }
    blocks.push({ type: 'code', lang: match[1] || 'text', content: match[2].replace(/\n$/, '') });
    lastIndex = regex.lastIndex;
  }
  if (lastIndex < raw.length) {
    blocks.push({ type: 'prose', content: raw.slice(lastIndex) });
  }
  return blocks;
}

function renderInline(text: string): React.ReactNode[] {
  const tokens: React.ReactNode[] = [];
  const regex = /(`[^`]+`|\*\*[^*]+\*\*|\[([^\]]+)\]\((https?:\/\/[^\s)]+)\))/g;
  let last = 0;
  let m: RegExpExecArray | null;
  let key = 0;
  while ((m = regex.exec(text)) !== null) {
    if (m.index > last) {
      tokens.push(text.slice(last, m.index));
    }
    const token = m[0];
    if (token.startsWith('`') && token.endsWith('`')) {
      tokens.push(<code key={key++}>{token.slice(1, -1)}</code>);
    } else if (token.startsWith('**') && token.endsWith('**')) {
      tokens.push(<strong key={key++}>{token.slice(2, -2)}</strong>);
    } else if (m[2] && m[3]) {
      tokens.push(
        <a
          key={key++}
          href={m[3]}
          target="_blank"
          rel="noopener noreferrer"
          className="text-[#D97757] underline underline-offset-2 hover:text-[#C66545]"
        >
          {m[2]}
        </a>
      );
    }
    last = regex.lastIndex;
  }
  if (last < text.length) {
    tokens.push(text.slice(last));
  }
  return tokens;
}

function CodeFence({
  lang,
  content,
  onPreviewHtml,
}: {
  lang: string;
  content: string;
  onPreviewHtml?: (html: string, title: string) => void;
}) {
  const [copied, setCopied] = useState(false);
  const isHtml = lang.toLowerCase() === 'html' || lang.toLowerCase() === 'htm';

  const onCopy = () => {
    navigator.clipboard?.writeText(content);
    setCopied(true);
    setTimeout(() => setCopied(false), 1400);
  };

  return (
    <div className="my-3 rounded-[8px] border border-[#E5E2D9] bg-[#F5F4EF] overflow-hidden font-sans">
      <div className="flex items-center justify-between px-3 py-1.5 border-b border-[#E5E2D9] text-[11px] text-[#6B6860]">
        <span className="font-mono">{lang}</span>
        <div className="flex items-center gap-3">
          {isHtml && onPreviewHtml && (
            <button
              type="button"
              onClick={() => onPreviewHtml(content, 'HTML 预览')}
              className="inline-flex items-center gap-1 text-[#D97757] hover:text-[#C66545] font-medium transition-colors cursor-pointer"
            >
              <Eye className="w-3 h-3" strokeWidth={1.5} />
              <span>右侧预览</span>
            </button>
          )}
          <button
            type="button"
            onClick={onCopy}
            className="inline-flex items-center gap-1 text-[#6B6860] hover:text-[#1F1E1D] transition-colors cursor-pointer"
          >
            {copied ? <Check className="w-3 h-3" strokeWidth={1.5} /> : <Copy className="w-3 h-3" strokeWidth={1.5} />}
            <span>{copied ? '已复制' : '复制'}</span>
          </button>
        </div>
      </div>
      <pre className="p-3 overflow-x-auto text-[12.5px] leading-[1.6] font-mono text-[#1F1E1D] m-0">
        <code>{content}</code>
      </pre>
    </div>
  );
}

function isTableRow(line: string): boolean {
  const t = line.trim();
  return t.startsWith('|') && t.endsWith('|') && t.length > 2;
}

function isTableSeparator(line: string): boolean {
  if (!isTableRow(line)) return false;
  const cells = line
    .trim()
    .slice(1, -1)
    .split('|')
    .map((c) => c.trim());
  return cells.length > 0 && cells.every((c) => /^:?-{2,}:?$/.test(c));
}

function splitTableCells(line: string): string[] {
  return line
    .trim()
    .slice(1, -1)
    .split('|')
    .map((c) => c.trim());
}

function renderProseSegment(segment: string, baseKey: number) {
  const lines = segment.split('\n');
  const elements: React.ReactNode[] = [];
  let listItems: string[] = [];
  let listOrdered = false;
  let paraBuf: string[] = [];
  let quoteBuf: string[] = [];
  let k = 0;

  const flushPara = () => {
    if (paraBuf.length === 0) return;
    elements.push(<p key={`${baseKey}-p-${k++}`}>{renderInline(paraBuf.join(' '))}</p>);
    paraBuf = [];
  };

  const flushQuote = () => {
    if (quoteBuf.length === 0) return;
    elements.push(
      <blockquote
        key={`${baseKey}-q-${k++}`}
        className="my-2.5 pl-3.5 border-l-2 border-[#D5D1C5] text-[#6B6860] text-[14.5px] leading-relaxed"
      >
        {renderInline(quoteBuf.join(' '))}
      </blockquote>
    );
    quoteBuf = [];
  };

  const flushList = () => {
    if (listItems.length === 0) return;
    const Tag = listOrdered ? 'ol' : 'ul';
    elements.push(
      <Tag key={`${baseKey}-l-${k++}`}>
        {listItems.map((item, idx) => (
          <li key={idx}>{renderInline(item)}</li>
        ))}
      </Tag>
    );
    listItems = [];
  };

  for (let i = 0; i < lines.length; i++) {
    const rawLine = lines[i];
    const trimmed = rawLine.trim();

    if (!trimmed) {
      flushPara();
      flushList();
      flushQuote();
      continue;
    }

    // GFM Markdown Table detection
    if (isTableRow(trimmed) && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
      flushPara();
      flushList();
      flushQuote();
      const headers = splitTableCells(trimmed);
      const rows: string[][] = [];
      i += 2;
      while (i < lines.length && isTableRow(lines[i])) {
        rows.push(splitTableCells(lines[i]));
        i++;
      }
      i--; // outer loop will increment
      elements.push(
        <div
          key={`${baseKey}-tbl-${k++}`}
          className="my-3 overflow-x-auto rounded-[8px] border border-[#E5E2D9] font-sans"
        >
          <table className="w-full border-collapse text-left text-[13px]">
            <thead>
              <tr className="bg-[#F5F4EF] border-b border-[#E5E2D9]">
                {headers.map((h, idx) => (
                  <th key={idx} className="px-3 py-2 font-medium text-[#1F1E1D]">
                    {renderInline(h)}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {rows.map((row, rIdx) => (
                <tr key={rIdx} className="border-b last:border-b-0 border-[#E5E2D9] bg-[#FAF9F5]">
                  {headers.map((_, cIdx) => (
                    <td key={cIdx} className="px-3 py-2 text-[#1F1E1D] align-top leading-relaxed">
                      {renderInline(row[cIdx] ?? '')}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      );
      continue;
    }

    if (trimmed.startsWith('> ')) {
      flushPara();
      flushList();
      quoteBuf.push(trimmed.slice(2));
      continue;
    }
    flushQuote();

    if (trimmed.startsWith('### ')) {
      flushPara();
      flushList();
      elements.push(<h3 key={`${baseKey}-h3-${k++}`}>{renderInline(trimmed.slice(4))}</h3>);
      continue;
    }
    if (trimmed.startsWith('## ')) {
      flushPara();
      flushList();
      elements.push(<h2 key={`${baseKey}-h2-${k++}`}>{renderInline(trimmed.slice(3))}</h2>);
      continue;
    }
    if (trimmed.startsWith('# ')) {
      flushPara();
      flushList();
      elements.push(<h1 key={`${baseKey}-h1-${k++}`}>{renderInline(trimmed.slice(2))}</h1>);
      continue;
    }
    const ulMatch = trimmed.match(/^[-*]\s+(.*)$/);
    if (ulMatch) {
      flushPara();
      if (listItems.length > 0 && listOrdered) flushList();
      listOrdered = false;
      listItems.push(ulMatch[1]);
      continue;
    }
    const olMatch = trimmed.match(/^\d+\.\s+(.*)$/);
    if (olMatch) {
      flushPara();
      if (listItems.length > 0 && !listOrdered) flushList();
      listOrdered = true;
      listItems.push(olMatch[1]);
      continue;
    }
    flushList();
    paraBuf.push(trimmed);
  }
  flushPara();
  flushList();
  flushQuote();

  return elements;
}

export const MarkdownEditorial: React.FC<MarkdownEditorialProps> = ({ text, onPreviewHtml }) => {
  const blocks = splitCodeBlocks(text);
  return (
    <div className="editorial-prose">
      {blocks.map((block, idx) =>
        block.type === 'code' ? (
          <CodeFence
            key={idx}
            lang={block.lang || 'text'}
            content={block.content}
            onPreviewHtml={onPreviewHtml}
          />
        ) : (
          <React.Fragment key={idx}>{renderProseSegment(block.content, idx)}</React.Fragment>
        )
      )}
    </div>
  );
};

import React, { useState } from 'react';
import { Check, Copy } from 'lucide-react';

interface MarkdownEditorialProps {
  text: string;
}

interface ParsedBlock {
  type: 'code' | 'prose';
  lang?: string;
  content: string;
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
  const regex = /(`[^`]+`|\*\*[^*]+\*\*)/g;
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
    }
    last = regex.lastIndex;
  }
  if (last < text.length) {
    tokens.push(text.slice(last));
  }
  return tokens;
}

function CodeFence({ lang, content }: { lang: string; content: string }) {
  const [copied, setCopied] = useState(false);

  const onCopy = () => {
    navigator.clipboard?.writeText(content);
    setCopied(true);
    setTimeout(() => setCopied(false), 1400);
  };

  return (
    <div className="my-3 rounded-[8px] border border-[#E5E2D9] bg-[#F5F4EF] overflow-hidden font-sans">
      <div className="flex items-center justify-between px-3 py-1.5 border-b border-[#E5E2D9] text-[11px] text-[#6B6860]">
        <span className="font-mono">{lang}</span>
        <button
          type="button"
          onClick={onCopy}
          className="inline-flex items-center gap-1 text-[#6B6860] hover:text-[#1F1E1D] transition-colors cursor-pointer"
        >
          {copied ? <Check className="w-3 h-3" strokeWidth={1.5} /> : <Copy className="w-3 h-3" strokeWidth={1.5} />}
          <span>{copied ? '已复制' : '复制'}</span>
        </button>
      </div>
      <pre className="p-3 overflow-x-auto text-[12.5px] leading-[1.6] font-mono text-[#1F1E1D] m-0">
        <code>{content}</code>
      </pre>
    </div>
  );
}

function renderProseSegment(segment: string, baseKey: number) {
  const lines = segment.split('\n');
  const elements: React.ReactNode[] = [];
  let listItems: string[] = [];
  let listOrdered = false;
  let paraBuf: string[] = [];
  let k = 0;

  const flushPara = () => {
    if (paraBuf.length === 0) return;
    elements.push(<p key={`${baseKey}-p-${k++}`}>{renderInline(paraBuf.join(' '))}</p>);
    paraBuf = [];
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

  for (const rawLine of lines) {
    const line = rawLine.trimEnd();
    const trimmed = line.trim();
    if (!trimmed) {
      flushPara();
      flushList();
      continue;
    }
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

  return elements;
}

export const MarkdownEditorial: React.FC<MarkdownEditorialProps> = ({ text }) => {
  const blocks = splitCodeBlocks(text);
  return (
    <div className="editorial-prose">
      {blocks.map((block, idx) =>
        block.type === 'code' ? (
          <CodeFence key={idx} lang={block.lang || 'text'} content={block.content} />
        ) : (
          <React.Fragment key={idx}>{renderProseSegment(block.content, idx)}</React.Fragment>
        )
      )}
    </div>
  );
};

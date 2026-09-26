'use client';
import { useRef, useState, type ReactNode } from 'react';
import { Button, Group, Modal, SegmentedControl, Text } from '@mantine/core';
import { IconArrowsMaximize } from '@tabler/icons-react';
import styles from './masking-scripts.module.css';

// Display-only coloring; syntax validity is determined by the server compiler.
function highlighted(source: string) {
  const tokens = source.split(/(--\[\[[\s\S]*?\]\]|--[^\n]*|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b(?:and|break|do|else|elseif|end|false|for|function|if|in|local|nil|not|or|repeat|return|then|true|until|while)\b|\b\d+(?:\.\d+)?\b)/g);
  return tokens.map((token, index) => <span key={index} className={token.startsWith('--') ? styles.tokenComment : /^['"]/.test(token) ? styles.tokenString : /^\d/.test(token) ? styles.tokenNumber : /^(and|break|do|else|elseif|end|false|for|function|if|in|local|nil|not|or|repeat|return|then|true|until|while)$/.test(token) ? styles.tokenKeyword : undefined}>{token}</span>);
}
export function LuaEditor({ value, onChange, readOnly, expanded = false, active = true, actions, feedback }: { value: string; onChange: (value: string) => void; readOnly: boolean; expanded?: boolean; active?: boolean; actions?: ReactNode; feedback?: ReactNode }) {
  const [view, setView] = useState('syntax');
  const [expandOpen, setExpandOpen] = useState(false);
  const [cursor, setCursor] = useState(0);
  const gutter = useRef<HTMLPreElement>(null);
  const colors = useRef<HTMLPreElement>(null);
  const input = useRef<HTMLTextAreaElement>(null);
  const before = value.slice(0, cursor);
  return <div>
    <Group justify="space-between" mb={6}><Text size="sm" fw={600}>Lua source</Text><Group gap={6}><SegmentedControl size="xs" aria-label="Editor view" value={view} onChange={next => { setView(next); requestAnimationFrame(() => { if (colors.current && input.current) { colors.current.scrollTop = input.current.scrollTop; colors.current.scrollLeft = input.current.scrollLeft; } }); }} data={[{ value: 'edit', label: 'Plain text' }, { value: 'syntax', label: 'Syntax view' }]} />{!expanded && <Button size="compact-xs" variant="default" leftSection={<IconArrowsMaximize size={14} />} onClick={() => setExpandOpen(true)}>Expand editor</Button>}</Group></Group>
    <div className={`${styles.codeShell} ${expanded ? styles.expandedCode : ''}`}>
      <pre aria-hidden="true" ref={gutter} className={styles.gutter}>{value.split('\n').map((_, index) => index + 1).join('\n')}</pre>
      <div className={styles.codeLayers}>
      {view === 'syntax' && <pre aria-hidden="true" ref={colors} className={styles.colorLayer}>{highlighted(value)}{'\n'}</pre>}
      <textarea ref={input} aria-label="Lua source" className={`${styles.codeArea} ${view === 'syntax' ? styles.highlightedInput : ''}`} spellCheck={false} autoCapitalize="off" autoCorrect="off" readOnly={readOnly} maxLength={20000} value={value}
        onChange={e => onChange(e.currentTarget.value)} onSelect={e => setCursor(e.currentTarget.selectionStart)} onScroll={e => {
          if (gutter.current) gutter.current.scrollTop = e.currentTarget.scrollTop;
          if (colors.current) { colors.current.scrollTop = e.currentTarget.scrollTop; colors.current.scrollLeft = e.currentTarget.scrollLeft; }
        }}
        onKeyDown={e => {
          // Tab remains keyboard navigation; Ctrl+] indents without trapping focus.
          if (e.ctrlKey && e.key === ']' && !readOnly) {
            e.preventDefault(); const target = e.currentTarget; const start = target.selectionStart; const end = target.selectionEnd;
            if (value.length - (end - start) + 2 > 20000) return;
            onChange(value.slice(0, start) + '  ' + value.slice(end)); requestAnimationFrame(() => { target.selectionStart = target.selectionEnd = start + 2; });
          }
        }} />
      </div>
    </div>
    <Text size="xs" c="dimmed" mt={5}>Line {before.split('\n').length}, column {before.length - before.lastIndexOf('\n')} · {value.length}/20,000 characters · Ctrl+] inserts two spaces</Text>
    {!expanded && <Modal opened={active && expandOpen} onClose={() => setExpandOpen(false)} title="Expanded Lua editor" fullScreen>
      <Group justify="space-between" mb="sm"><Text size="sm" c="dimmed">Same draft. Closing keeps edits. Use the Test bench to run a sample.</Text>{actions}</Group>
      <div className={styles.expandedFeedback} aria-live="polite">{feedback}</div>
      <LuaEditor value={value} onChange={onChange} readOnly={readOnly} expanded />
      <Group justify="flex-end" mt="sm"><Button onClick={() => setExpandOpen(false)}>Return to workbench</Button></Group>
    </Modal>}
  </div>;
}

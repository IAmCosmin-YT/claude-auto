// Maps what Claude Code is doing to the mascot's animation states and to short spoken updates.

/** Activities the app knows how to animate. Keep in sync with Activity.kt. */
export const ACTIVITIES = [
  'idle', 'thinking', 'coding', 'reading', 'searching', 'terminal', 'browsing', 'mcp',
  'screenshot', 'recording', 'computer', 'agents', 'planning', 'media', 'waiting', 'done', 'error',
];

const short = (s, n = 60) => {
  if (!s) return '';
  const t = String(s).replace(/\s+/g, ' ').trim();
  return t.length > n ? `${t.slice(0, n - 1)}…` : t;
};
const base = (p) => (p ? String(p).split(/[\\/]/).pop() : '');

/** Returns { activity, detail, spoken } for a tool call. */
export function activityForTool(name, input = {}) {
  const n = String(name || '');
  if (/^mcp__claude_auto__take_screenshot$/.test(n)) return { activity: 'screenshot', detail: input.window_title || 'Desktop', spoken: 'Taking a screenshot.' };
  if (/^mcp__claude_auto__record_clip$/.test(n)) return { activity: 'recording', detail: `${input.seconds || ''}s clip`, spoken: 'Recording a clip.' };
  if (/^mcp__claude_auto__send_media$/.test(n)) return { activity: 'media', detail: base(input.path), spoken: 'Sending you something to look at.' };
  if (/^mcp__claude_auto__/.test(n)) return { activity: 'mcp', detail: n.replace(/^mcp__claude_auto__/, ''), spoken: '' };
  if (/computer[-_]?use|__computer$|__(left_click|screenshot|type|key|scroll|mouse_move|double_click|zoom)$/i.test(n)) return { activity: 'computer', detail: short(n.split('__').pop()), spoken: 'Using the computer.' };
  if (/^mcp__/.test(n)) {
    const [, server, toolName] = n.split('__');
    return { activity: 'mcp', detail: `${server} · ${toolName}`, spoken: `Using ${String(server).replace(/[-_]/g, ' ')}.` };
  }
  switch (n) {
    case 'Edit': case 'MultiEdit': case 'Write': case 'NotebookEdit':
      return { activity: 'coding', detail: base(input.file_path || input.notebook_path), spoken: `Editing ${base(input.file_path || input.notebook_path) || 'code'}.` };
    case 'Read': return { activity: 'reading', detail: base(input.file_path), spoken: '' };
    case 'Grep': case 'Glob': case 'LSP': case 'ToolSearch':
      return { activity: 'searching', detail: short(input.pattern || input.query || ''), spoken: '' };
    case 'Bash': case 'PowerShell': case 'Monitor':
      return { activity: 'terminal', detail: short(input.description || input.command), spoken: input.description ? `${short(input.description, 80)}.` : 'Running a command.' };
    case 'WebSearch': case 'WebFetch':
      return { activity: 'browsing', detail: short(input.query || input.url), spoken: 'Searching the web.' };
    case 'Task': case 'Agent': case 'SendMessage':
      return { activity: 'agents', detail: short(input.description || input.subagent_type), spoken: 'Sending a helper on it.' };
    case 'TodoWrite': case 'TaskCreate': case 'TaskUpdate': case 'EnterPlanMode': case 'ExitPlanMode':
      return { activity: 'planning', detail: 'Planning', spoken: '' };
    case 'Skill': return { activity: 'mcp', detail: `skill · ${short(input.skill || input.command)}`, spoken: '' };
    case 'AskUserQuestion': return { activity: 'waiting', detail: 'Question for you', spoken: '' };
    default: return { activity: 'thinking', detail: n, spoken: '' };
  }
}

/** One-line description of a tool call, used for permission prompts on the car. */
export function describeToolCall(name, input = {}) {
  const a = activityForTool(name, input);
  switch (name) {
    case 'Bash': case 'PowerShell': return `Run: ${short(input.command, 140)}`;
    case 'Write': return `Create ${base(input.file_path)}`;
    case 'Edit': case 'MultiEdit': return `Edit ${base(input.file_path)}`;
    case 'WebFetch': return `Open ${short(input.url, 100)}`;
    default: return `${name.replace(/^mcp__/, '').replace(/__/g, ' · ')}${a.detail ? ` — ${a.detail}` : ''}`;
  }
}

/**
 * Builds what the car reads aloud from Claude's final reply: no code blocks, no markdown,
 * no long paths, at most ~3 sentences.
 */
export function spokenSummary(textIn, maxChars = 420) {
  if (!textIn) return '';
  let hadCode = false;
  let t = String(textIn).replace(/```[\s\S]*?```/g, () => { hadCode = true; return ' '; });
  t = t
    .replace(/`([^`]{0,40})`/g, '$1')
    .replace(/`[^`]*`/g, ' ')
    .replace(/!\[[^\]]*\]\([^)]*\)/g, ' ')
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .replace(/^#{1,6}\s*/gm, '')
    .replace(/^\s*[-*+]\s+/gm, '')
    .replace(/^\s*\d+\.\s+/gm, '')
    .replace(/\|/g, ' ')
    .replace(/[*_~>]+/g, '')
    .replace(/[A-Za-z]:\\[^\s]+|\/(?:[\w.-]+\/)+[\w.-]+/g, (m) => base(m))
    .replace(/https?:\/\/\S+/g, 'a link')
    .replace(/\s+/g, ' ')
    .trim();
  const sentences = t.match(/[^.!?]+[.!?]+|[^.!?]+$/g) || [];
  let out = '';
  for (const s of sentences) {
    if ((out + s).length > maxChars) break;
    out += s;
    if (out.split(/[.!?]/).length > 4) break;
  }
  out = out.trim() || t.slice(0, maxChars);
  if (hadCode) out += ' The code is on screen.';
  return out.trim();
}

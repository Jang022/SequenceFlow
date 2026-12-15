import React, { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import {
  ArrowDown, ArrowLeft, ArrowRight, ArrowUp, Box, Check, ChevronDown, ChevronRight,
  CircleAlert, CircleStop, Clock3, CodeXml, File, Folder, FolderOpen, Globe2,
  GripVertical, Layers3, Monitor, Play, Plus, Search, Settings2,
  SquareTerminal, Target, Trash2, X,
} from 'lucide-react';
import './style.css';

const id = () => crypto.randomUUID();
const STORE = 'sequenceflow.profiles.v1';
const LAST_RUN = 'sequenceflow.last-run.v1';
const terminal = new Set(['COMPLETED', 'FAILED', 'TIMED_OUT', 'CANCELLED']);
const conditions = {
  STARTED: '실행 직후',
  WINDOW_CLOSED: '창이 닫히면',
  PROCESS_EXITED: '프로세스가 종료되면',
};
const statusLabels = {
  QUEUED: '실행 대기', RUNNING: '실행 중', WATCHING: '종료 대기',
  STEP_COMPLETED: '단계 완료', COMPLETED: '실행 완료', FAILED: '실행 실패',
  TIMED_OUT: '대기 시간 초과', CANCELLING: '취소 중', CANCELLED: '실행 취소됨',
};
const friendly = {
  'charmap.exe': '문자표', 'notepad.exe': '메모장', 'mspaint.exe': '그림판',
  'calc.exe': '계산기', 'explorer.exe': '파일 탐색기', 'cmd.exe': '명령 프롬프트',
};
const shortName = (path) => path.split(/[\\/]/).at(-1);
const labelFor = (name) => friendly[name.toLowerCase()] || name;
const sameExecutable = (left, right) =>
  left.replaceAll('/', '\\').toLowerCase() === right.replaceAll('/', '\\').toLowerCase();

function monitorOverride(step) {
  const path = step.monitorExecutable.trim();
  return step.launchType === 'PROGRAM' && sameExecutable(path, step.target.trim()) ? '' : path;
}

const isGameLauncher = (step) =>
  step.gameLauncher ?? Boolean(step.automationId || step.buttonName);

function makeStep(file) {
  const launchType = file.launchType || (file.kind === 'program' ? 'PROGRAM' : 'FILE');
  return {
    id: id(),
    name: file.label || labelFor(file.name),
    launchType,
    target: file.path,
    completion: 'WINDOW_CLOSED',
    monitorExecutable: '',
    windowTitleContains: '',
    completionTimeoutSeconds: '',
    requireZeroExitCode: false,
    gameLauncher: false,
  };
}

function initialProfiles() {
  try {
    const saved = JSON.parse(localStorage.getItem(STORE));
    if (Array.isArray(saved) && saved.length) return saved;
  } catch {
    // A usable default also covers unavailable browser storage.
  }
  return [{
    id: id(),
    name: '작업 시작',
    steps: [
      makeStep({ name: 'charmap.exe', path: 'C:\\Windows\\System32\\charmap.exe', kind: 'program' }),
      makeStep({ name: 'notepad.exe', path: 'C:\\Windows\\System32\\notepad.exe', kind: 'program' }),
    ],
  }];
}

function readLastRun() {
  try {
    return JSON.parse(localStorage.getItem(LAST_RUN));
  } catch {
    return null;
  }
}

async function request(path, options) {
  const response = await fetch(path, options);
  let body;
  try { body = await response.json(); } catch { /* A stopped local service can return an empty response. */ }
  if (!response.ok) {
    const fallback = response.status === 409 ? '이미 실행 중인 시퀀스가 있습니다.'
      : response.status >= 500 ? 'SequenceFlow 서버에 연결할 수 없습니다.'
        : `요청에 실패했습니다. (HTTP ${response.status})`;
    const error = new Error(body?.message || body?.detail || fallback);
    error.status = response.status;
    throw error;
  }
  return body;
}

function libraryInput(query) {
  const value = query.trim().replace(/^"(.+)"$/, '$1');
  if (/^[a-z]:(?:$|[\\/])|^\\\\/i.test(value)) return { mode: 'path', value };
  if (/^[a-z][a-z\d+.-]*:\/\//i.test(value)) {
    try {
      const address = new URL(value);
      if (['file:', 'javascript:', 'vbscript:', 'data:', 'blob:', 'about:', 'chrome:', 'edge:'].includes(address.protocol)) {
        throw new Error();
      }
      return { mode: 'url', value, entry: { name: address.hostname || value, path: value, kind: 'url', launchType: 'URL' } };
    } catch {
      return { mode: 'url', value, error: 'https:// 또는 설치된 앱의 실행 주소를 입력하세요.' };
    }
  }
  return { mode: 'name', value };
}

function useLibrary(enabled) {
  const [roots, setRoots] = useState([]);
  const [root, setRoot] = useState('');
  const [folder, setFolder] = useState('');
  const [query, setQuery] = useState('');
  const [offset, setOffset] = useState(0);
  const [result, setResult] = useState({ entries: [] });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const input = libraryInput(query);
  const searchAll = input.mode === 'name' && Boolean(input.value);
  const browseFolders = !input.value;

  useEffect(() => {
    if (!enabled || roots.length) return undefined;
    const abort = new AbortController();
    request('/library/roots', { signal: abort.signal }).then((data) => {
      setRoots(data);
      setRoot(data[0]?.id ?? '');
      if (!data.length) setLoading(false);
    }).catch((err) => {
      if (!abort.signal.aborted) { setError(err.message); setLoading(false); }
    });
    return () => abort.abort();
  }, [enabled, roots.length]);

  useEffect(() => {
    if (!enabled) return undefined;
    const input = libraryInput(query);
    if (input.mode === 'url') {
      setResult({ entries: input.entry ? [input.entry] : [] });
      setLoading(false);
      setError(input.error || '');
      return undefined;
    }
    const globalSearch = input.mode === 'name' && Boolean(input.value);
    if (input.mode === 'name' && !globalSearch && !root) return undefined;
    const abort = new AbortController();
    setLoading(true);
    setError('');
    const timer = setTimeout(() => {
      const direct = input.mode === 'path';
      const endpoint = direct ? '/library/path' : globalSearch ? '/library/search' : '/library/files';
      const params = new URLSearchParams(direct ? { value: input.value }
        : globalSearch ? { query: input.value, offset: String(offset) }
        : { root, folder, offset: String(offset) });
      request(endpoint + '?' + params, { signal: abort.signal }).then((data) => {
        if (abort.signal.aborted) return;
        if (direct) {
          setResult({ entries: [{ ...data.entry, rootId: data.rootId }] });
          return;
        }
        const entries = globalSearch ? data.entries.map(({ entry, rootId }) => ({ ...entry, rootId })) : data.entries;
        const page = { ...data, nextOffset: offset + entries.length };
        setResult((previous) => offset
          ? { ...page, entries: [...new Map([...previous.entries, ...entries].map((entry) => [entry.path, entry])).values()] }
          : { ...page, entries });
      }).catch((err) => {
        if (!abort.signal.aborted) { setError(err.message); setResult({ entries: [] }); }
      }).finally(() => {
        if (!abort.signal.aborted) setLoading(false);
      });
    }, query ? 180 : 0);
    return () => { clearTimeout(timer); abort.abort(); };
  }, [enabled, root, folder, query, offset]);

  const reset = () => { setOffset(0); setResult({ entries: [] }); };
  return {
    roots, root, folder, query, result, loading, error, browseFolders, searchAll, direct: input.mode !== 'name',
    changeRoot(value) { setRoot(value); setFolder(''); setQuery(''); reset(); },
    changeFolder(value, rootId) { if (rootId !== undefined) setRoot(rootId); setFolder(value); setQuery(''); reset(); },
    changeQuery(value) { setQuery(value); reset(); },
    more() { setOffset(result.nextOffset); },
  };
}

function iconFor(name, kind = 'program') {
  if (kind === 'folder') return [Folder, 'sand'];
  if (kind === 'file') return [File, 'slate'];
  if (kind === 'url') return [Globe2, 'aqua'];
  const lower = name.toLowerCase();
  if (lower.includes('cmd') || lower.includes('powershell')) return [SquareTerminal, 'slate'];
  if (lower.includes('paint')) return [Box, 'pink'];
  if (lower.includes('notepad')) return [File, 'blue'];
  if (lower.includes('calc')) return [CodeXml, 'aqua'];
  if (lower.includes('explorer')) return [Folder, 'sand'];
  return [Monitor, 'lavender'];
}

function AppIcon({ name, kind, className = '' }) {
  const [Icon, tone] = iconFor(name, kind);
  return <span className={`app-icon ${tone} ${className}`}><Icon size={17} strokeWidth={1.8} /></span>;
}

function Library({ library, onAdd, onRemove, onGrab, searchInput }) {
  const canEdit = Boolean(onAdd);
  const [kind, setKind] = useState('all');
  const visible = library.result.entries.filter((entry) =>
    library.direct || kind === 'all' || entry.kind === 'folder' || entry.kind === kind);
  const pathParts = library.folder.split(/[\\/]/).filter(Boolean);
  function select(entry) {
    if (entry.kind === 'folder') library.changeFolder(entry.relative, entry.rootId);
    else onAdd?.(entry);
  }
  return (
    <section className="library-panel">
      <div className="panel-title">
        <div className="section-symbol"><FolderOpen size={18} /></div>
        <div><h2>파일 목록</h2><p>시퀀스에 추가할 앱과 파일</p></div>
      </div>
      <div className="library-controls">
        <form className="search-field" onSubmit={(event) => {
          event.preventDefault();
          if (!library.loading && visible.length === 1) select(visible[0]);
        }}>
          <Search size={17} />
          <input ref={searchInput} aria-label="파일 이름, 경로 또는 주소" placeholder="파일 이름, 경로 또는 주소" value={library.query}
            onChange={(event) => library.changeQuery(event.target.value)} />
          {library.query && <button type="button" className="icon-button compact" title="검색 지우기" onClick={() => library.changeQuery('')}><X size={14} /></button>}
        </form>
        {library.browseFolders && <div className="location-row">
          <label className="location-field"><Folder size={15} />
            <select aria-label="파일 위치" value={library.root} onChange={(event) => library.changeRoot(event.target.value)}>
              {!library.roots.length && <option value="">파일 위치 없음</option>}
              {library.roots.map((item) => <option key={item.id} value={item.id}>{item.label}</option>)}
            </select><ChevronDown size={13} />
          </label>
        </div>}
        {library.browseFolders && pathParts.length > 0 && (
          <button className="breadcrumbs" onClick={() => library.changeFolder(pathParts.slice(0, -1).join('/'))}>
            <ArrowLeft size={14} /> {pathParts.join(' / ')}
          </button>
        )}
        {!library.direct && <div className="file-filters" aria-label="파일 종류">
          {[['all', '전체'], ['program', '앱'], ['file', '파일']].map(([value, label]) => (
            <button key={value} aria-pressed={kind === value} className={kind === value ? 'selected' : ''} onClick={() => setKind(value)}>{label}</button>
          ))}
        </div>}
      </div>
      <div className="file-list">
        {visible.map((entry) => {
          const content = <>
            <AppIcon name={entry.name} kind={entry.kind} />
            <span className="file-text"><strong>{labelFor(entry.name)}</strong>
              <small title={entry.path}>{library.direct || library.searchAll ? entry.path : entry.kind === 'folder' ? '폴더' : entry.name}</small></span>
          </>;
          if (!canEdit && entry.kind !== 'folder') {
            return <div className="file-row file-preview" key={entry.path} title={entry.path}>{content}</div>;
          }
          return <button type="button" key={entry.path} className={`file-row ${entry.kind === 'folder' ? 'folder-row' : ''}`}
            onPointerDown={(event) => {
              if (entry.kind !== 'folder') onGrab(event, { type: 'library', entry, label: labelFor(entry.name) });
            }}
            title={entry.path}
            aria-label={entry.kind === 'folder' ? undefined : `${labelFor(entry.name)} 추가`}
            onClick={() => select(entry)}
            onContextMenu={(event) => {
              if (entry.kind !== 'folder') { event.preventDefault(); onRemove(entry.path); }
            }}>
            {content}
            {entry.kind === 'folder' ? <ChevronRight className="row-action" size={15} />
              : <span className="file-add-indicator" aria-hidden="true"><Plus size={15} /></span>}
          </button>;
        })}
        {!visible.length && <div className="empty short">
          {library.loading ? (library.searchAll ? '모든 위치에서 검색 중…' : '파일을 불러오는 중…')
            : library.error || (library.searchAll ? '검색 결과가 없습니다.' : '표시할 파일이 없습니다.')}
        </div>}
        {library.result.hasMore && <button className="text-button more-button" disabled={library.loading} onClick={library.more}>
          {library.loading ? '불러오는 중…' : '더 보기'}
        </button>}
        {library.result.truncated && <p className="search-limit">
          {library.searchAll ? '일부 위치는 검색 범위가 제한됩니다. 파일의 전체 경로를 입력할 수 있습니다.' : '이 위치에 표시할 파일이 더 있습니다.'}
        </p>}
      </div>
      {canEdit && <div className="library-footer"><GripVertical size={15} /> 클릭하거나 드래그해서 추가</div>}
    </section>
  );
}

function StepCard({ step, index, total, selected, running, onExpand, onChange, onDelete, onMove, onGrab, dragTarget }) {
  const locked = Boolean(running);
  const kind = { URL: 'url', FILE: 'file' }[step.launchType] || 'program';
  const over = dragTarget?.kind === 'stage' && dragTarget.id === step.id;
  const monitorOver = dragTarget?.kind === 'monitor' && dragTarget.id === step.id;
  const explicitMonitor = monitorOverride(step);
  const gameLauncher = isGameLauncher(step);
  const monitorLabel = explicitMonitor || (step.launchType === 'PROGRAM' ? step.target : '');
  return (
    <article className={`step-card ${over ? 'step-over' : ''} ${running === index + 1 ? 'running-step' : ''}`}
      data-drop="stage" data-step-id={step.id}>
      <div className="step-header">
        <button className="drag-handle" title="단계 순서 변경" aria-label={`${index + 1}단계 순서 변경`}
          onPointerDown={(event) => onGrab(event, { type: 'stage', id: step.id, label: step.name })}>
          <GripVertical size={18} />
        </button>
        <span className="step-index">{String(index + 1).padStart(2, '0')}</span>
        <AppIcon name={shortName(step.target)} kind={kind} />
        <div className="step-name"><strong>{step.name}</strong><small title={step.target}>{step.target}</small></div>
        {running === index + 1 && <span className="small-status"><span /> 진행 중</span>}
        <button className="icon-button step-option" aria-label={`${step.name} 설정`} aria-expanded={selected} onClick={onExpand} title="단계 설정">
          <ChevronDown size={17} className={selected ? 'turn' : ''} />
        </button>
        <button className="icon-button step-option delete-button" disabled={locked} aria-label={`${step.name} 삭제`} onClick={onDelete} title="단계 삭제"><X size={16} /></button>
      </div>
      <div className="step-fields">
        <label className="condition-field">
          <Clock3 size={15} /><span>다음 단계</span>
          <select aria-label={`${step.name} 완료 조건`} disabled={locked} value={step.completion}
            onChange={(event) => onChange({ completion: event.target.value })}>
            {Object.entries(conditions).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </select><ChevronDown size={12} />
        </label>
        <div className={`monitor-field ${monitorOver ? 'drop-active' : ''} ${monitorLabel ? 'assigned' : ''}`}
          data-drop="monitor" data-step-id={step.id}>
          <Target size={15} /><span>{explicitMonitor ? '감시 대상' : '기본 감시 대상'}</span>
          <strong title={monitorLabel}>{monitorLabel ? shortName(monitorLabel)
            : step.completion === 'STARTED' ? '실행 요청만 확인'
            : gameLauncher ? '런처가 연 게임 창' : 'Windows에서 연 창'}</strong>
          {explicitMonitor && <button disabled={locked} className="icon-button compact" aria-label="기본 감시 대상으로 되돌리기" onClick={() => onChange({ monitorExecutable: '' })}><X size={13} /></button>}
        </div>
      </div>
      {selected && (
        <div className="advanced">
          <div className="advanced-grid">
            <label>단계 이름<input value={step.name} disabled={locked} onChange={(event) => onChange({ name: event.target.value })} /></label>
            <label>창 제목에 포함할 문구<input value={step.windowTitleContains} disabled={locked || step.completion !== 'WINDOW_CLOSED'}
              onChange={(event) => onChange({ windowTitleContains: event.target.value })} /></label>
            <label>종료 대기 제한 (초)<input type="number" min="1" step="1" placeholder="기본 3600초" value={step.completionTimeoutSeconds}
              disabled={locked || step.completion === 'STARTED'} onChange={(event) => onChange({ completionTimeoutSeconds: event.target.value })} /></label>
            <label>다른 감시 대상 EXE (선택)<input value={step.monitorExecutable} disabled={locked} placeholder="다른 게임 EXE를 감시할 때만 지정"
              onChange={(event) => onChange({ monitorExecutable: event.target.value })} /></label>
          </div>
          <label className="checkbox launcher-checkbox">
            <input type="checkbox" checked={gameLauncher} disabled={locked}
              onChange={(event) => onChange({ gameLauncher: event.target.checked })} />
            런처에서 게임 시작
          </label>
          <div className="advanced-footer">
            <label className="checkbox"><input type="checkbox" checked={step.requireZeroExitCode}
              disabled={locked || step.completion !== 'PROCESS_EXITED'} onChange={(event) => onChange({ requireZeroExitCode: event.target.checked })} /> 종료 코드가 0일 때만 진행</label>
            <div className="move-buttons">
              <button className="icon-button" disabled={locked || index === 0} aria-label="위로 이동" onClick={() => onMove(-1)}><ArrowUp size={16} /></button>
              <button className="icon-button" disabled={locked || index + 1 === total} aria-label="아래로 이동" onClick={() => onMove(1)}><ArrowDown size={16} /></button>
            </div>
          </div>
        </div>
      )}
    </article>
  );
}

function toPayload(steps, startStep) {
  return steps.map((step, index) => {
    // Keep the original step positions for progress updates.
    if (index < startStep - 1) return null;
    const monitorExecutable = monitorOverride(step);
    const gameLauncher = isGameLauncher(step);
    const name = step.name.trim();
    const timeout = step.completion === 'STARTED' ? '' : step.completionTimeoutSeconds;
    const fail = (message) => { throw new Error(`${index + 1}단계 ${message}`); };
    if (!name) fail('이름을 입력하세요.');
    if (step.launchType !== 'PROGRAM' && step.completion === 'PROCESS_EXITED' && !monitorExecutable && !gameLauncher) {
      fail('파일이나 주소의 종료를 기다리려면 감시 대상 EXE를 지정하세요.');
    }
    if (timeout && (!Number.isSafeInteger(Number(timeout)) || Number(timeout) < 1)) fail('종료 대기 시간을 1초 이상의 정수로 입력하세요.');
    return {
      name, target: step.target, launchType: step.launchType, completion: step.completion,
      ...(monitorExecutable && { monitorExecutable }),
      ...(step.completion === 'WINDOW_CLOSED' && step.windowTitleContains.trim() && { windowTitleContains: step.windowTitleContains.trim() }),
      ...(timeout && { completionTimeoutSeconds: Number(timeout) }),
      ...(step.completion === 'PROCESS_EXITED' && step.requireZeroExitCode && { requireZeroExitCode: true }),
      ...(gameLauncher && { gameLauncher: true }),
    };
  });
}

function SequenceStartControls({ item, busy, onStart }) {
  const [selectedId, setSelectedId] = useState('');
  const selectedIndex = item.steps.findIndex((step) => step.id === selectedId);
  const startIndex = Math.max(0, selectedIndex);
  return (
    <div className="sequence-start-controls">
      {item.steps.length > 1 && <select aria-label="시작 단계" disabled={busy}
        value={item.steps[startIndex].id} onChange={(event) => setSelectedId(event.target.value)}>
        {item.steps.map((step, index) => (
          <option key={step.id} value={step.id}>{index + 1}단계부터 · {step.name.trim() || '이름 없는 단계'}</option>
        ))}
      </select>}
      <button type="button" className="button primary" disabled={busy || !item.steps.length}
        onClick={() => onStart(item, startIndex + 1)}><Play size={14} fill="currentColor" /> 실행</button>
    </div>
  );
}

function App() {
  const [profiles, setProfiles] = useState(initialProfiles);
  const [profileId, setProfileId] = useState(() => readLastRun()?.profileId || profiles[0].id);
  const profile = profiles.find((item) => item.id === profileId) ?? profiles[0];
  const [tab, setTab] = useState('sequences');
  const [editing, setEditing] = useState(false);
  const [fileLibraryOpen, setFileLibraryOpen] = useState(false);
  const [expanded, setExpanded] = useState(null);
  const [profileOpen, setProfileOpen] = useState(null);
  const [dragView, setDragView] = useState(null);
  const [online, setOnline] = useState(null);
  const [run, setRun] = useState(() => readLastRun()?.run ?? null);
  const [pending, setPending] = useState(false);
  const [cancelPending, setCancelPending] = useState(false);
  const [error, setError] = useState('');
  const suppressClick = useRef(false);
  const stopDrag = useRef(null);
  const fileSearch = useRef(null);
  const editingSequence = tab === 'sequences' && editing;
  const showingFileLibrary = editingSequence && fileLibraryOpen;
  const library = useLibrary(tab === 'files' || showingFileLibrary);
  const busy = pending || Boolean(run && !terminal.has(run.state));
  const runKey = run?.runId;
  const finished = Boolean(run && terminal.has(run.state));

  useEffect(() => {
    const bridge = window.chrome?.webview;
    if (!bridge) return;
    const actions = [...document.querySelectorAll('.widget-actions button')]
      .filter((button) => button.getClientRects().length && getComputedStyle(button).visibility === 'visible')
      .map((button) => button.textContent.trim());
    const revision = document.querySelector('meta[name="sequenceflow-revision"]')?.content;
    bridge.postMessage({ type: 'widget-ready', revision, actions });
  }, []);

  useEffect(() => {
    if (showingFileLibrary) {
      fileSearch.current?.focus();
      fileSearch.current?.scrollIntoView({ block: 'nearest' });
    }
  }, [showingFileLibrary]);

  useEffect(() => {
    try { localStorage.setItem(STORE, JSON.stringify(profiles)); } catch { /* The current editing session remains available. */ }
  }, [profiles]);

  useEffect(() => {
    try {
      if (run) localStorage.setItem(LAST_RUN, JSON.stringify({ profileId, run }));
      else localStorage.removeItem(LAST_RUN);
    } catch { /* The live status remains available until this tab closes. */ }
  }, [profileId, run]);

  useEffect(() => {
    const abort = new AbortController();
    async function check() {
      try { await request('/api/windows', { signal: abort.signal }); if (!abort.signal.aborted) setOnline(true); }
      catch { if (!abort.signal.aborted) setOnline(false); }
    }
    check();
    const interval = setInterval(check, 7000);
    return () => { abort.abort(); clearInterval(interval); };
  }, []);

  useEffect(() => {
    if (!runKey || finished) return undefined;
    const abort = new AbortController();
    let timer;
    async function poll() {
      try {
        const status = await request('/api/sequences/runs/' + runKey, { signal: abort.signal });
        if (abort.signal.aborted) return;
        setRun((previous) => previous?.runId === runKey && !(previous.state === 'CANCELLING' && !terminal.has(status.state) && status.state !== 'CANCELLING') ? status : previous);
        if (!terminal.has(status.state)) timer = setTimeout(poll, 450);
      } catch (err) {
        if (abort.signal.aborted) return;
        if (err.status === 404) {
          setRun(null);
          setError('서버에 이전 실행 기록이 없습니다. 새로 실행할 수 있습니다.');
          return;
        }
        setError(err.message);
        timer = setTimeout(poll, 1500);
      }
    }
    poll();
    return () => { abort.abort(); clearTimeout(timer); };
  }, [runKey, finished]);

  useEffect(() => () => stopDrag.current?.(), []);

  function editProfile(change) {
    setProfiles((previous) => previous.map((item) => item.id === profile.id ? change(item) : item));
  }

  function newProfile() {
    if (busy) return;
    const item = { id: id(), name: '새 시퀀스', steps: [] };
    setProfiles((previous) => [...previous, item]);
    chooseProfile(item.id);
  }

  function chooseProfile(next) {
    if (busy) return;
    setProfileId(next);
    setExpanded(null);
    setError('');
    setRun(null);
    setTab('sequences');
    setFileLibraryOpen(false);
    setEditing(true);
  }

  function deleteProfile() {
    if (busy || profiles.length < 2) return;
    const remaining = profiles.filter((item) => item.id !== profile.id);
    setProfiles(remaining);
    chooseProfile(remaining[0].id);
  }

  function add(entry, before) {
    if (busy || entry.kind === 'folder') return;
    if (profile.steps.length >= 20) { setError('한 시퀀스에는 최대 20단계를 추가할 수 있습니다.'); return; }
    setError('');
    const stage = makeStep(entry);
    editProfile((item) => {
      const index = before ? item.steps.findIndex((step) => step.id === before) : item.steps.length;
      return { ...item, steps: item.steps.toSpliced(index < 0 ? item.steps.length : index, 0, stage) };
    });
  }

  function removeByPath(path) {
    if (busy) return;
    editProfile((item) => {
      const index = item.steps.findLastIndex((step) => step.target === path);
      return index < 0 ? item : { ...item, steps: item.steps.toSpliced(index, 1) };
    });
  }

  function changeStep(stepId, values) {
    if (busy) return;
    editProfile((item) => ({ ...item, steps: item.steps.map((step) => step.id === stepId ? { ...step, ...values } : step) }));
  }

  function removeStep(stepId) {
    if (!busy) editProfile((item) => ({ ...item, steps: item.steps.filter((step) => step.id !== stepId) }));
  }

  function moveStep(stepId, offset) {
    if (busy) return;
    editProfile((item) => {
      const index = item.steps.findIndex((step) => step.id === stepId);
      if (index < 0 || index + offset < 0 || index + offset >= item.steps.length) return item;
      return { ...item, steps: item.steps.toSpliced(index, 1).toSpliced(index + offset, 0, item.steps[index]) };
    });
  }

  function reorder(item, before) {
    if (!item || busy) return;
    if (item.type === 'library') { add(item.entry, before); return; }
    if (item.type !== 'stage' || item.id === before) return;
    editProfile((profileItem) => {
      const steps = profileItem.steps.filter((step) => step.id !== item.id);
      const current = profileItem.steps.find((step) => step.id === item.id);
      const index = before ? steps.findIndex((step) => step.id === before) : steps.length;
      return current ? { ...profileItem, steps: steps.toSpliced(index < 0 ? steps.length : index, 0, current) } : profileItem;
    });
  }

  function grab(event, item) {
    if (busy || event.button !== 0 || !event.isPrimary) return;
    stopDrag.current?.();
    const startX = event.clientX;
    const startY = event.clientY;
    const pointerId = event.pointerId;
    let moving = false;

    function targetAt(pointer) {
      const hit = document.elementFromPoint(pointer.clientX, pointer.clientY);
      const selector = item.type === 'stage' ? '[data-drop="stage"], [data-drop="end"]' : '[data-drop]';
      const target = hit?.closest(selector);
      return target ? { kind: target.dataset.drop, id: target.dataset.stepId } : null;
    }

    function move(pointer) {
      if (pointer.pointerId !== pointerId) return;
      if (!moving && Math.hypot(pointer.clientX - startX, pointer.clientY - startY) < 6) return;
      moving = true;
      pointer.preventDefault();
      setDragView({ label: item.label, x: pointer.clientX, y: pointer.clientY, target: targetAt(pointer) });
    }

    function clean() {
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', finish);
      window.removeEventListener('pointercancel', finish);
      window.removeEventListener('blur', clean);
      setDragView(null);
      stopDrag.current = null;
    }

    function finish(pointer) {
      if (pointer.pointerId !== pointerId) return;
      clean();
      if (!moving || pointer.type === 'pointercancel') return;
      suppressClick.current = true;
      setTimeout(() => { suppressClick.current = false; }, 0);
      const target = targetAt(pointer);
      if (!target) return;
      if (target.kind === 'monitor') {
        if (item.entry.kind === 'program') {
          changeStep(target.id, { monitorExecutable: item.entry.path });
          setError('');
        } else {
          setError('감시 대상으로는 EXE 파일을 지정하세요.');
        }
      } else {
        reorder(item, target.id);
      }
    }

    stopDrag.current = clean;
    window.addEventListener('pointermove', move, { passive: false });
    window.addEventListener('pointerup', finish);
    window.addEventListener('pointercancel', finish);
    window.addEventListener('blur', clean);
  }

  async function start(item, startStep = 1) {
    if (busy || !item.steps.length) return;
    setError('');
    setPending(true);
    setProfileId(item.id);
    try {
      const steps = toPayload(item.steps, startStep);
      const next = await request('/api/sequences/run', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ steps, startStep }),
      });
      setOnline(true);
      setRun(next);
    } catch (err) { setError(err.message); }
    finally { setPending(false); }
  }

  async function cancel() {
    if (!runKey || finished || cancelPending) return;
    setCancelPending(true);
    setError('');
    try {
      const next = await request(`/api/sequences/runs/${runKey}/cancel`, { method: 'POST' });
      setRun((previous) => previous?.runId === runKey && !terminal.has(previous.state) ? next : previous);
    } catch (err) { setError(err.message); }
    finally { setCancelPending(false); }
  }

  const viewedStep = run?.stepNumber || 0;
  const activeStep = busy && viewedStep ? viewedStep : 0;

  const editorSteps = (
      <div className="steps">
        {profile.steps.map((step, index) => (
          <StepCard key={step.id} step={step} index={index} total={profile.steps.length}
            running={busy ? activeStep || -1 : 0} selected={expanded === step.id}
            onExpand={() => setExpanded(expanded === step.id ? null : step.id)}
            onChange={(change) => changeStep(step.id, change)}
            onDelete={() => removeStep(step.id)} onMove={(direction) => moveStep(step.id, direction)}
            onGrab={grab} dragTarget={dragView?.target} />
        ))}
      </div>
  );
  const profileCards = (
    <section className="profiles-panel" aria-label="저장된 시퀀스">
      {profiles.map((item) => (
        <article className="profile-card" key={item.id}>
          <div className="profile-row">
            <button className="profile-launch" onClick={() => start(item)} disabled={busy || !item.steps.length} title="시퀀스 실행">
              <span className="section-symbol violet"><Play size={17} /></span>
              <span><strong>{item.name.trim() || '이름 없는 시퀀스'}</strong><small>{item.steps.length}단계</small></span>
            </button>
            <button className="icon-button" aria-label={`${item.name.trim() || '이름 없는 시퀀스'} 구성 펼치기`} aria-expanded={profileOpen === item.id}
              onClick={() => setProfileOpen(profileOpen === item.id ? null : item.id)}><ChevronDown size={18} className={profileOpen === item.id ? 'turn' : ''} /></button>
          </div>
          {profileOpen === item.id && <div className="profile-contents">
            {item.steps.map((step, index) => <div className="profile-step-summary" key={step.id}><span>{index + 1}</span>{step.name}</div>)}
            {item.steps.length > 0 && <SequenceStartControls item={item} busy={busy} onStart={start} />}
            <button className="text-button" disabled={busy} onClick={() => chooseProfile(item.id)}><Settings2 size={15} /> 구성 편집 <ArrowRight size={14} /></button>
          </div>}
        </article>
      ))}
    </section>
  );
  const tabs = <nav className="main-tabs" aria-label="작업공간 보기">
    {[[ 'files', '파일', FolderOpen ], [ 'sequences', '시퀀스', Layers3 ]].map(([value, label, Icon]) => (
      <button key={value} className={`nav-button ${tab === value ? 'current' : ''}`} aria-current={tab === value ? 'page' : undefined}
        onClick={() => {
          if (value !== 'sequences' || tab !== 'sequences') setEditing(false);
          setTab(value);
        }}><Icon size={17} />{label}</button>
    ))}
  </nav>;
  const connection = <span className={`connection ${online === false ? 'offline' : ''}`} title="로컬 SequenceFlow 백엔드 연결 상태">
    <i />{online === null ? '연결 확인 중' : online ? '서버 연결됨' : '서버 오프라인'}
  </span>;
  const runInfo = <div className="run-info" aria-live="polite">
    <div className={`run-icon ${run?.state === 'FAILED' || run?.state === 'TIMED_OUT' ? 'danger' : ''}`}>
      {run?.state === 'COMPLETED' ? <Check size={17} /> : run?.state === 'FAILED' ? <CircleAlert size={17} /> : <Clock3 size={17} />}
    </div>
    <div><strong>{pending ? '실행 요청 중' : run ? statusLabels[run.state] || run.state : '실행 준비'}</strong>
      <small>{run ? [run.stepName, run.message].filter(Boolean).join(' · ') : '위에서 아래로 순서대로 실행'}</small></div>
  </div>;
  const stopButton = busy && runKey && <button className="button secondary stop-button" onClick={cancel}
    disabled={cancelPending || run?.state === 'CANCELLING'}><CircleStop size={17} />
    {cancelPending || run?.state === 'CANCELLING' ? '취소 중' : '실행 취소'}
  </button>;
  const feedback = error && <div className="error-banner" role="alert"><CircleAlert size={17} /><span>{error}</span>
    <button className="icon-button" onClick={() => setError('')} aria-label="오류 닫기"><X size={15} /></button></div>;
  const dragPreview = dragView && <div className="drag-preview" aria-hidden="true" style={{ left: dragView.x + 12, top: dragView.y + 12 }}>
      <GripVertical size={16} />{dragView.label}
    </div>;
  function blockDragClick(event) {
    if (suppressClick.current) { event.preventDefault(); event.stopPropagation(); }
  }

  return <div className="widget-shell" onClickCapture={blockDragClick}>
    <header className="widget-top">
      {tabs}
      <div className="widget-actions" aria-label="시퀀스 편집 작업">
        <button className="button primary" onClick={newProfile} disabled={busy}><Plus size={16} />새 시퀀스</button>
      </div>
    </header>
    <main className={`widget-main ${editingSequence ? 'editing-sequence' : ''}`}>
      {tab === 'files' && <Library library={library} />}
      {tab === 'sequences' && !editing && <>
        <div className="widget-section-heading">
          <h1>내 시퀀스</h1>
        </div>
        {profileCards}
      </>}
      {editingSequence && <section className="widget-editor" aria-label="시퀀스 편집">
        <div className="widget-editor-header">
          <input aria-label="시퀀스 이름" value={profile.name} disabled={busy}
            onChange={(event) => editProfile((item) => ({ ...item, name: event.target.value }))} />
          {profiles.length > 1 && <button className="icon-button" disabled={busy} onClick={deleteProfile}
            aria-label="시퀀스 삭제" title="시퀀스 삭제"><Trash2 size={15} /></button>}
          <button className="text-button" onClick={() => setEditing(false)}><Check size={15} /> 완료</button>
        </div>
        <div className="stage-heading">
          <h2>실행 단계</h2><span>{profile.steps.length}단계</span>
        </div>
        <div className="widget-stage-scroll" role="region" aria-label="실행 단계 목록" tabIndex={0}>{editorSteps}</div>
        <div className="editor-file-library" id="sequence-file-library" hidden={!showingFileLibrary}>
          {showingFileLibrary && <Library library={library} onAdd={add} onRemove={removeByPath} onGrab={grab} searchInput={fileSearch} />}
        </div>
      </section>}
      {feedback}
    </main>
    {editingSequence && (
      <button type="button" className={`add-drop editor-file-toggle ${dragView?.target?.kind === 'end' ? 'drop-active' : ''}`}
        disabled={busy} data-drop="end" aria-expanded={fileLibraryOpen} aria-controls="sequence-file-library"
        onClick={() => setFileLibraryOpen((open) => !open)}>
        <span>{fileLibraryOpen ? <ChevronDown size={17} className="turn" /> : <Plus size={17} />}</span>
        {fileLibraryOpen ? '파일 목록 접기' : '파일 추가'}
      </button>
    )}
    <footer className="widget-footer">
      {busy || run ? runInfo : connection}
      {stopButton}
      {!busy && editingSequence && <SequenceStartControls key={profile.id} item={profile} busy={busy} onStart={start} />}
    </footer>
    {dragPreview}
  </div>;
}

createRoot(document.getElementById('root')).render(<App />);

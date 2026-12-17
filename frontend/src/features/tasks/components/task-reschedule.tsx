import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import type { TaskRead, RecommendationRead } from '@/features/tasks/task.types';
import type { TaskReadApi, RescheduleOutcome, RescheduleOption, RescheduleScope } from '@/features/tasks/api/task-read.api';
import { currentSync } from '@/features/tasks/api/task-read.api';
import { localDateTimeKey, seoulToday, shiftLocalMinutes, taskDateLabel, taskTimeLabel, validLocalDateTime } from '@/features/tasks/task-time';
import { TimetableDialog } from '@/features/timetable/components/timetable-dialog';

const QUICK_SHIFTS = [
  { minutes: -30, label: '30분 앞당기기' },
  { minutes: 30, label: '30분 늦추기' },
  { minutes: 60, label: '1시간 늦추기' },
];

function timeRange(start: string, end: string) {
  const endDate = start.slice(0, 10) === end.slice(0, 10) ? '' : `${taskDateLabel(end)} `;
  return `${taskDateLabel(start)} ${taskTimeLabel(start)}–${endDate}${taskTimeLabel(end)}`;
}

function failureNotice(error: unknown) {
  const code = (error as { code?: string } | null)?.code;
  switch (code) {
    case 'TASK_RESCHEDULE_CONFLICT':
      return '이 시간에는 다른 일정이 있거나 일정 사이 여유 시간이 부족해요. 날짜나 시작 시간을 바꿔 주세요.';
    case 'TASK_RESCHEDULE_CONDITIONS':
      return '이 시간은 가용 시간, 마감일, 허용 기간 또는 제외 날짜 조건에 맞지 않아요.';
    case 'TASK_RESCHEDULE_ACCOUNT_MISMATCH':
    case 'GOOGLE_CALENDAR_NOT_CONNECTED':
      return '이 일정을 등록했던 Google 계정을 다시 연결해 주세요.';
    case 'GOOGLE_CALENDAR_EVENT_MISMATCH':
      return 'Google Calendar에서 일정이 바뀌었거나 안전하게 수정할 수 없는 상태예요. Google 일정을 확인해 주세요.';
    case 'INVALID_TASK_STATUS_TRANSITION':
    case 'TASK_RESCHEDULE_STALE':
    case 'CONFLICT_USER_OPERATION':
      return '다른 곳에서 일정 상태가 바뀌었어요. 현재 일정을 다시 확인해 주세요.';
    default:
      return '';
  }
}

export function TaskRescheduleAction({ task, sync, api, onChanged, onRefresh }: {
  task: TaskRead;
  sync: RecommendationRead;
  api: TaskReadApi;
  onChanged: () => void;
  onRefresh: () => void;
}) {
  const [open, setOpen] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);

  const attempted = useRef(false);
  if (task.status !== 'SCHEDULED' || sync.status !== 'SYNCED' || !task.scheduledStartAt || !task.scheduledEndAt) return null;
  const pending = sync.pendingRescheduleStartAt;
  const currentStart = task.scheduledStartAt;
  const currentEnd = task.scheduledEndAt;
  const inFuture = new Date(`${currentStart.slice(0, 16)}:00+09:00`).getTime() > Date.now();
  if (!pending && !inFuture && !open) return null;

  return <>
    <button ref={trigger} type="button" className="link-btn reschedule-action" onClick={() => { attempted.current = false; setOpen(true); }}>
      {pending ? '변경 결과 확인' : '시간 변경'}
    </button>
    {open && <RescheduleDialog key={task.id} task={task} sync={sync} api={api}
      currentStart={currentStart} currentEnd={currentEnd}
      onAttempt={() => { attempted.current = true; }}
      onClose={() => { setOpen(false); if (attempted.current) onRefresh(); }}
      fallbackFocus={() => trigger.current?.focus()}
      onChanged={() => { setOpen(false); onChanged(); }} />}
  </>;
}

export type NaturalRescheduleDraft = {
  startAt: string | null;
};

export function RescheduleDialog({ task, sync, api, currentStart, currentEnd, onAttempt, onClose, fallbackFocus, onChanged, naturalDraft }: {
  task: TaskRead;
  sync: RecommendationRead;
  api: TaskReadApi;
  currentStart: string;
  currentEnd: string;
  onAttempt: () => void;
  onClose: () => void;
  fallbackFocus: () => void;
  onChanged: () => void;
  naturalDraft?: NaturalRescheduleDraft;
}) {
  const natural = naturalDraft !== undefined;
  const initial = (sync.pendingRescheduleStartAt ?? naturalDraft?.startAt ?? currentStart).slice(0, 16);
  const [date, setDate] = useState(initial.slice(0, 10));
  const [time, setTime] = useState(initial.slice(11));
  const [revision, setRevision] = useState(sync.scheduleRevision ?? null);
  const [pending, setPending] = useState(Boolean(sync.pendingRescheduleStartAt));
  const [canRetry, setCanRetry] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');
  const [mode, setMode] = useState<'direct' | 'options'>('direct');
  const [scope, setScope] = useState<RescheduleScope>('SAME_DAY');
  const [options, setOptions] = useState<RescheduleOption[] | null>(null);
  const [selectedOption, setSelectedOption] = useState<string | null>(null);
  const [searching, setSearching] = useState(false);
  const [editingNaturalTime, setEditingNaturalTime] = useState(natural && naturalDraft.startAt === null);
  const [awaitingNaturalResult, setAwaitingNaturalResult] = useState(false);
  const searchRequest = useRef<AbortController | null>(null);
  const inFlight = useRef(false);
  const alive = useRef(false);
  const selectedRevision = useRef(sync.scheduleRevision ?? null);
  const naturalDateInput = useRef<HTMLInputElement>(null);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
      searchRequest.current?.abort();
    };
  }, []);
  useEffect(() => {
    if (natural && editingNaturalTime && !pending) naturalDateInput.current?.focus();
  }, [editingNaturalTime, natural, pending]);
  const draft = `${date}T${time}`;
  const valid = validLocalDateTime(draft);
  const end = valid ? shiftLocalMinutes(draft, task.durationMinutes) : null;
  const unchanged = draft === currentStart.slice(0, 16);
  const past = valid && new Date(`${draft}:00+09:00`).getTime() <= Date.now();
  const canSubmit = !busy && valid && !unchanged && !past && (natural || mode === 'direct' || selectedOption === draft);

  function applyOutcome(outcome: RescheduleOutcome) {
    if (outcome === 'CHANGED') {
      onChanged();
      return;
    }
    setAwaitingNaturalResult(false);
    if (outcome === 'UNCHANGED') {
      setPending(false);
      setCanRetry(false);
      setNotice('기존 시간이 유지됐어요. 일정을 새로고침한 뒤 다시 변경할 수 있어요.');
      return;
    }
    setPending(true);
    setCanRetry(outcome === 'RETRYABLE');
    setNotice(outcome === 'RETRYABLE'
      ? 'Google Calendar에 기존 시간이 보여요. 결과를 다시 확인하거나 같은 시간으로 다시 시도할 수 있어요.'
      : outcome === 'EXTERNAL_CHANGE'
        ? 'Google Calendar의 시간이 화면의 두 시간과 달라요. Google에서 현재 또는 변경할 시간으로 맞춘 뒤 다시 확인해 주세요.'
        : '변경 결과를 아직 확인하지 못했어요. Google Calendar와 연결 상태를 확인해 주세요.');
  }

  async function reloadAttempt(keepEditing = false, knownOutcome?: RescheduleOutcome, keepChecking = false) {
    const [latest, history] = await Promise.all([api.read(task.id), api.history(task.id)]);
    if (!alive.current) return;
    if (latest.status === 'SCHEDULED'
      && latest.scheduledStartAt?.slice(0, 16) === draft
      && latest.scheduledEndAt?.slice(0, 16) === end?.slice(0, 16)) {
      onChanged();
      return;
    }
    const state = currentSync(latest, history);
    const sameSnapshot = latest.status === 'SCHEDULED' && latest.scheduledStartAt && latest.scheduledEndAt
      && localDateTimeKey(latest.scheduledStartAt) === localDateTimeKey(currentStart)
      && localDateTimeKey(latest.scheduledEndAt) === localDateTimeKey(currentEnd)
      && latest.durationMinutes === task.durationMinutes;
    const samePendingTarget = state?.pendingRescheduleStartAt?.slice(0, 16) === draft;
    if (natural && state?.pendingRescheduleStartAt
      && (!sameSnapshot || !samePendingTarget || state.scheduleRevision === selectedRevision.current)) {
      setPending(false);
      setCanRetry(false);
      setAwaitingNaturalResult(false);
      setNotice('다른 일정 변경 요청을 확인하고 있어요. 현재 일정을 다시 확인한 뒤 다시 선택해 주세요.');
      return;
    }
    setCanRetry(false);
    setRevision(state?.scheduleRevision ?? null);
    if (state?.pendingRescheduleStartAt) {
      const target = state.pendingRescheduleStartAt.slice(0, 16);
      setDate(target.slice(0, 10));
      setTime(target.slice(11));
      setPending(true);
      setAwaitingNaturalResult(false);
      if (knownOutcome && samePendingTarget) applyOutcome(knownOutcome);
      else setNotice('변경 결과를 아직 확인하지 못했어요. 상태를 다시 확인해 주세요.');
      return state.scheduleRevision ?? null;
    } else {
      setPending(keepChecking);
      setAwaitingNaturalResult(keepChecking);
      if (!keepEditing || !state || (natural
        ? !sameSnapshot || state.status !== 'SYNCED' || (state.scheduleRevision ?? null) !== selectedRevision.current
        : latest.scheduledStartAt?.slice(0, 16) !== currentStart.slice(0, 16))) {
        setNotice(keepChecking
          ? '변경 결과를 아직 확인하지 못했어요. 연결이 되면 다시 확인해 주세요.'
          : '확인 중인 요청이 없어요. 닫고 현재 일정을 확인해 주세요.');
      }
    }
  }

  async function run(action: 'move' | 'check' | 'retry' | 'keep') {
    if (inFlight.current) return;
    inFlight.current = true;
    onAttempt();
    setBusy(true);
    setError('');
    setNotice('');
    try {
      let recoveryRevision = revision;
      if (action === 'check' && awaitingNaturalResult) {
        recoveryRevision = await reloadAttempt(false, undefined, true) ?? null;
        if (!recoveryRevision || !alive.current) return;
      }
      const outcome = action === 'move'
        ? await api.reschedule(task.id, draft, natural ? selectedRevision.current : revision, mode === 'options' ? scope : undefined)
        : recoveryRevision ? await api.resolveReschedule(task.id, recoveryRevision, action) : null;
      if (outcome && alive.current) applyOutcome(outcome);
      if (!outcome || action === 'move' && outcome !== 'CHANGED' && outcome !== 'UNCHANGED') {
        await reloadAttempt(false, outcome ?? undefined, natural && (action === 'move' || action === 'check'));
      }
    } catch (failure) {
      if (!alive.current) return;
      const message = failureNotice(failure);
      setError(message);
      try {
        const code = (failure as { code?: string } | null)?.code;
        const canEdit = action === 'move' && (code === 'TASK_RESCHEDULE_CONFLICT' || code === 'TASK_RESCHEDULE_CONDITIONS');
        await reloadAttempt(canEdit, undefined, natural && action === 'move' && !message);
        if (alive.current && canEdit && mode === 'options') {
          setOptions(null);
          setSelectedOption(null);
        }
      } catch {
        if (!alive.current) return;
        setPending(true);
        setCanRetry(false);
        setAwaitingNaturalResult(natural && (action === 'move' || action === 'check'));
        setNotice('변경 결과를 확인하지 못했어요. 연결이 되면 다시 확인해 주세요.');
      }
    } finally {
      inFlight.current = false;
      if (alive.current) setBusy(false);
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (natural) return;
    if (!pending && canSubmit && !notice) void run('move');
  }

  function choose(nextDate: string, nextTime: string) {
    setDate(nextDate);
    setTime(nextTime);
    setError('');
  }

  function adjust(minutes: number) {
    if (!valid) return;
    const next = shiftLocalMinutes(draft, minutes);
    choose(next.slice(0, 10), next.slice(11));
  }

  function resetOptions() {
    searchRequest.current?.abort();
    searchRequest.current = null;
    setSearching(false);
    setOptions(null);
    setSelectedOption(null);
    choose(currentStart.slice(0, 10), currentStart.slice(11, 16));
  }

  function switchMode(next: typeof mode) {
    if (next === mode) return;
    resetOptions();
    setMode(next);
  }

  function changeScope(next: RescheduleScope) {
    if (next === scope) return;
    resetOptions();
    setScope(next);
  }

  async function search(nextScope: RescheduleScope) {
    if (searchRequest.current && !searchRequest.current.signal.aborted && nextScope === scope) return;
    resetOptions();
    setScope(nextScope);
    const request = new AbortController();
    searchRequest.current = request;
    setSearching(true);
    try {
      const result = await api.rescheduleOptions(task.id, nextScope, request.signal);
      if (request.signal.aborted) return;
      if (result.scheduleRevision !== revision || localDateTimeKey(result.currentStartAt) !== localDateTimeKey(currentStart)
        || localDateTimeKey(result.currentEndAt) !== localDateTimeKey(currentEnd)) {
        setNotice('다른 곳에서 일정 상태가 바뀌었어요. 닫고 현재 일정을 다시 확인해 주세요.');
        onAttempt();
        return;
      }
      setOptions(result.candidates);
    } catch (failure) {
      if (!request.signal.aborted) {
        const message = failureNotice(failure);
        const code = (failure as { code?: string } | null)?.code;
        if (code === 'TASK_RESCHEDULE_STALE' || code === 'CONFLICT_USER_OPERATION' || code === 'INVALID_TASK_STATUS_TRANSITION') {
          setNotice('다른 곳에서 일정 상태가 바뀌었어요. 닫고 현재 일정을 다시 확인해 주세요.');
          onAttempt();
        } else {
          setError(message || 'Google Calendar에서 새 시간을 확인하지 못했어요. 잠시 후 다시 찾아 주세요.');
        }
      }
    } finally {
      if (searchRequest.current === request) {
        searchRequest.current = null;
        setSearching(false);
      }
    }
  }

  return <TimetableDialog title={natural ? '일정 변경 내용을 확인해 주세요' : '언제로 옮길까요?'} busy={busy} onClose={onClose} fallbackFocus={fallbackFocus}>
    <form className="reschedule-form" onSubmit={submit} aria-busy={busy}>
      <p className="reschedule-title"><strong>{task.title}</strong> <span>· {task.durationMinutes}분</span></p>
      <dl className="reschedule-summary">
        <div><dt>현재 일정</dt><dd>{timeRange(currentStart, currentEnd)}</dd></div>
        {end && (natural ? naturalDraft.startAt !== null || !unchanged : mode === 'direct' || selectedOption || pending)
          && <div className={natural ? "reschedule-destination" : undefined}><dt>변경할 일정</dt><dd>{timeRange(draft, end)}</dd></div>}
      </dl>
      {natural && !pending && !notice && <>
        {naturalDraft.startAt === null && <p>새 날짜와 시작 시간을 골라 주세요.</p>}
        <p>기존 소요 시간 {task.durationMinutes}분을 유지해요.</p>
        {(task.dateRequired !== false && (task.preferredDate || task.preferredDayOfWeek) || task.timeRequired === true)
          && <p>이번 변경에는 새로 고른 날짜와 시작 시간을 적용해요.</p>}
        {!editingNaturalTime && <button type="button" className="btn btn-secondary" disabled={busy}
          onClick={() => setEditingNaturalTime(true)}>시간 직접 수정</button>}
        {editingNaturalTime && <fieldset className="reschedule-fields" disabled={busy}>
          <legend>변경할 날짜와 시작 시간</legend>
          <div className="reschedule-inputs">
            <label className="field">날짜<input ref={naturalDateInput} type="date" min={seoulToday(new Date())} value={date} required
              onChange={(event) => choose(event.target.value, time)} /></label>
            <label className="field">시작 시간<input type="time" value={time} required
              onChange={(event) => choose(date, event.target.value)} /></label>
          </div>
        </fieldset>}
        {past && <p role="status">현재보다 늦은 시작 시간을 골라 주세요.</p>}
      </>}
      {!natural && !pending && !notice && <>
        <div className="reschedule-quick" role="group" aria-label="시간 변경 방식">
          <button type="button" className={`btn ${mode === 'direct' ? 'btn-primary' : 'btn-secondary'}`}
            aria-pressed={mode === 'direct'} disabled={busy} onClick={() => switchMode('direct')}>직접 변경</button>
          <button type="button" className={`btn ${mode === 'options' ? 'btn-primary' : 'btn-secondary'}`}
            aria-pressed={mode === 'options'} disabled={busy} onClick={() => switchMode('options')}>다른 시간 추천</button>
        </div>
        {mode === 'direct' ? <>
        <fieldset className="reschedule-fields" disabled={busy}>
          <legend>시작 시간 빠르게 조정</legend>
          <div className="reschedule-quick">
            {QUICK_SHIFTS.map((option) => <button key={option.minutes} type="button" className="btn btn-secondary"
              disabled={!valid} onClick={() => adjust(option.minutes)}>{option.label}</button>)}
          </div>
          <p>시작 시간이 바뀌어요. 소요 시간은 그대로예요.</p>
          <div className="reschedule-inputs">
            <label className="field">날짜<input type="date" min={seoulToday(new Date())} value={date} required
              onChange={(event) => choose(event.target.value, time)} /></label>
            <label className="field">시작 시간<input type="time" value={time} required
              onChange={(event) => choose(date, event.target.value)} /></label>
          </div>
        </fieldset>
        {(task.dateRequired !== false && (task.preferredDate || task.preferredDayOfWeek) || task.timeRequired === true) && <p>이번 변경에는 새로 고른 날짜와 시작 시간을 적용해요.</p>}
        </> : <>
          <fieldset className="reschedule-fields reschedule-scopes" disabled={busy}>
            <legend>새 시간 찾을 범위</legend>
            <label><input type="radio" name="reschedule-scope" checked={scope === 'SAME_DAY'}
              onChange={() => changeScope('SAME_DAY')} /> 같은 날 다른 시간</label>
            <label><input type="radio" name="reschedule-scope" checked={scope === 'FLEXIBLE_DATE'}
              onChange={() => changeScope('FLEXIBLE_DATE')} /> 다른 날짜도 가능</label>
            <p>{scope === 'SAME_DAY' ? `${taskDateLabel(currentStart)} 안에서 찾아봐요.` : '현재 날짜와 다른 날짜까지 함께 찾아봐요.'} 소요 시간은 그대로예요.</p>
            {task.timeRequired && task.preferredTimeRange && task.preferredTimeRange !== 'ANYTIME'
              && <p>처음 요청에 저장된 시간대 안에서 다른 시작 시간을 찾아봐요.</p>}
            {scope === 'FLEXIBLE_DATE' && task.dateRequired !== false && (task.preferredDate || task.preferredDayOfWeek)
              && <p>처음 지정한 날짜나 요일과 다른 날도 찾아봐요.</p>}
          </fieldset>
          <button type="button" className="btn btn-secondary" disabled={busy || searching}
            onClick={() => void search(scope)}>새로운 시간 찾기</button>
          {searching && <p role="status">Google Calendar를 확인하고 새 시간을 찾고 있어요…</p>}
          {options && options.length === 0 && <p role="status">{scope === 'SAME_DAY'
            ? '이 날에는 새로 추천할 시간이 없어요.' : '현재 조건에 맞는 새 시간이 없어요.'}</p>}
          {options && options.length === 0 && scope === 'SAME_DAY' && <button type="button" className="btn btn-secondary"
            onClick={() => void search('FLEXIBLE_DATE')}>다른 날짜도 찾아보기</button>}
          {options && options.length > 0 && <div className="candidate-list reschedule-options" aria-label="새로운 시간 후보">
            {options.map((item, index) => {
              const start = item.startAt.slice(0, 16);
              const selected = selectedOption === start;
              return <article className={`candidate${selected ? ' selected' : ''}`} key={start} aria-label={`${index + 1}순위 시간 후보`}>
                <div><strong>{index + 1}순위</strong>
                  <p className="candidate-time">{timeRange(item.startAt, item.endAt)}</p>
                  {item.reason && <p className="candidate-reason">{item.reason}</p>}
                </div>
                <div className="candidate-side">
                  <span className="od-stat">추천 적합도 <strong>{item.fitScore.toFixed(1)}점</strong></span>
                  <button type="button" className={`btn ${selected ? 'btn-primary' : 'btn-secondary'}`} aria-pressed={selected}
                    disabled={busy || new Date(`${start}:00+09:00`).getTime() <= Date.now()}
                    onClick={() => {
                      choose(start.slice(0, 10), start.slice(11));
                      setSelectedOption(start);
                    }}>{selected ? '선택한 시간' : '이 시간 선택'}</button>
                </div>
              </article>;
            })}
          </div>}
        </>}
        {past && <p role="status">현재보다 늦은 시작 시간을 골라 주세요.</p>}
      </>}
      {notice && <p role="status">{notice}</p>}
      {error && <p className="notice error" role="alert">{error}</p>}
      {busy && <p role="status">Google Calendar에서 시간을 확인하고 있어요…</p>}
      <div className="reschedule-actions">
        {pending ? <>
          <button type="button" className="btn btn-primary" disabled={busy} onClick={() => void run('check')}>변경 결과 다시 확인</button>
          {canRetry && <>
            <button type="button" className="btn btn-secondary" disabled={busy} onClick={() => void run('retry')}>같은 시간으로 다시 시도</button>
            <button type="button" className="btn btn-secondary" disabled={busy} onClick={() => void run('keep')}>기존 시간 유지</button>
          </>}
        </> : natural ? <>
          {!notice && <><p>최종 확인하면 Google Calendar에도 같은 시간으로 반영돼요.</p>
            <button type="button" className="btn btn-secondary" disabled={busy} onClick={onClose}>돌아가기</button>
            <button type="button" className="btn btn-primary" disabled={!canSubmit} onClick={() => void run('move')}>이 시간으로 변경</button>
          </>}
        </> : <>
          {!notice && <><p>{mode === 'options' && !selectedOption
            ? '변경을 확정하기 전까지 기존 일정이 유지돼요.' : 'Google Calendar에도 같은 시간으로 반영돼요.'}</p>
            <button className="btn btn-primary" disabled={!canSubmit}>이 시간으로 변경</button>
          </>}
        </>}
      </div>
    </form>
  </TimetableDialog>;
}

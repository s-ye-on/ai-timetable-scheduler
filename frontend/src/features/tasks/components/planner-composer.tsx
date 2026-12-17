import { useEffect, useMemo, useRef, useState } from 'react';
import { AppIcon } from '@/app/components/app-icon';
import { TimetableIcon } from '@/features/timetable/components/timetable-icon';
import type { RecommendationRead, TaskRead, TaskReadClient } from '@/features/tasks/task.types';
import { TaskReadApi } from '@/features/tasks/api/task-read.api';
import { localDateTimeKey, shiftLocalMinutes, validLocalDateTime } from '@/features/tasks/task-time';
import { RescheduleDialog } from '@/features/tasks/components/task-reschedule';
import { TaskPlanningApi } from '@/features/tasks/api/task-planning.api';
import type { NaturalLanguageSubmission, RescheduleAnalysis, RescheduleTarget, RescheduleTargetCandidate, RescheduleTargets } from '@/features/tasks/api/task-planning.api';
import { usePlannerAction } from '@/features/tasks/hooks/use-planner-action';
import { plannerError } from '@/features/tasks/planner-error';

const DURATION_OPTIONS = [60, 120, 180, 'custom'] as const;
const HOUR_OPTIONS = Array.from({ length: 24 }, (_, hour) => hour);
const MINUTE_OPTIONS = [0, 30];
type DurationChoice = (typeof DURATION_OPTIONS)[number];

type ReschedulePreview =
  | { kind: 'ready'; task: TaskRead; sync: RecommendationRead; currentStart: string; currentEnd: string; startAt: string | null }
  | { kind: 'stale' };

export function PlannerComposer({ client, onTaskCreated, onScheduleRefresh, compact = false }: {
  client: TaskReadClient;
  onTaskCreated: (taskId: number) => void;
  onScheduleRefresh?: () => void;
  compact?: boolean;
}) {
  const api = useMemo(() => new TaskPlanningApi(client), [client]);
  const taskApi = useMemo(() => new TaskReadApi(client), [client]);
  const [message, setMessage] = useState(''); const [validation, setValidation] = useState('');
  const [durationChoice, setDurationChoice] = useState<DurationChoice | null>(null);
  const [customDuration, setCustomDuration] = useState({ hours: 1, minutes: 0 });
  const [durationError, setDurationError] = useState('');
  const [clarifyChoice, setClarifyChoice] = useState<'CREATE' | 'RESCHEDULE' | null>(null);
  const [clarifyCreateAttempted, setClarifyCreateAttempted] = useState(false);
  const [reschedule, setReschedule] = useState<RescheduleAnalysis | null>(null);
  const [selectedTarget, setSelectedTarget] = useState<RescheduleTargetCandidate | null>(null);
  const [changedTaskId, setChangedTaskId] = useState<number | null>(null);
  const attemptedMove = useRef(false);
  const [targetPage, setTargetPage] = useState(0);
  const resultHeading = useRef<HTMLHeadingElement>(null);
  const successMessage = useRef<HTMLParagraphElement>(null);
  const action = usePlannerAction<NaturalLanguageSubmission>();
  const targetLookup = usePlannerAction<RescheduleTargets>();
  const preview = usePlannerAction<ReschedulePreview>();
  const failure = action.error ? plannerError(action.error, 'analysis') : null;
  useEffect(() => {
    if ((action.data && action.data.kind !== 'CREATED') || targetLookup.data || targetLookup.error) resultHeading.current?.focus();
  }, [action.data, clarifyChoice, targetLookup.data, targetLookup.error]);
  function clearReschedule() {
    setReschedule(null);
    setSelectedTarget(null);
    preview.discardReadOnlyRequest();
    setChangedTaskId(null);
    setTargetPage(0);
    targetLookup.discardReadOnlyRequest();
  }
  function resetResult() {
    setClarifyChoice(null);
    setClarifyCreateAttempted(false);
    clearReschedule();
    action.invalidate();
  }
  function change(value: string) { setMessage(value); setValidation(''); resetResult(); }
  function chooseDuration(value: DurationChoice) {
    setDurationChoice(value);
    setDurationError('');
    resetResult();
  }
  function changeCustomDuration(hours: number, minutes: number) {
    setCustomDuration({ hours, minutes });
    setDurationError('');
    resetResult();
  }
  function submit(requestedOperation?: 'CREATE') {
    const minutes = durationChoice === 'custom' ? customDuration.hours * 60 + customDuration.minutes : durationChoice;
    if (requestedOperation === 'CREATE') setClarifyCreateAttempted(true);
    clearReschedule();
    void action.run(() => api.submit(message, minutes ?? undefined, requestedOperation), (result) => {
      if (result.kind === 'CREATED') onTaskCreated(result.task.id);
      if (result.kind === 'RESCHEDULE') {
        setReschedule(result.reschedule);
        if (!result.reschedule.ambiguousDate) searchTargets(result.reschedule.target);
      }
    });
  }
  function searchTargets(target: RescheduleTarget, page = 0) {
    if (!target.title && !target.date) return;
    setSelectedTarget(null);
    preview.discardReadOnlyRequest();
    setTargetPage(page);
    void targetLookup.run(() => api.findRescheduleTargets(target, page));
  }
  function openPreview(candidate: RescheduleTargetCandidate) {
    if (!reschedule || reschedule.ambiguousDate) return;
    attemptedMove.current = false;
    void preview.run(() => readReschedulePreview(taskApi, candidate, reschedule.change));
  }

  function closePreview() {
    preview.discardReadOnlyRequest();
    if (attemptedMove.current) {
      onScheduleRefresh?.();
      if (reschedule) searchTargets(reschedule.target, targetPage);
    }
  }

  function resolveAmbiguousDate(role: 'target' | 'change') {
    if (!reschedule?.ambiguousDate) return;
    const resolved = {
      ...reschedule,
      target: { ...reschedule.target, date: role === 'target' ? reschedule.ambiguousDate : null },
      change: { ...reschedule.change, date: role === 'change' ? reschedule.ambiguousDate : null },
      ambiguousDate: null,
    };
    setReschedule(resolved);
    searchTargets(resolved.target);
  }
  function analyze(event: React.FormEvent) {
    event.preventDefault();
    if (!message.trim() || message.length > 500) { setValidation(message.trim() ? '500자 이내로 입력해 주세요.' : '분석할 일정 내용을 입력해 주세요.'); return; }
    if (action.data?.kind === 'CLARIFY' && clarifyCreateAttempted) {
      setValidation('내용을 보완한 뒤 다시 요청해 주세요.');
      document.getElementById('natural-message')?.focus();
      return;
    }
    if (action.data?.kind === 'CLARIFY' && clarifyChoice === 'RESCHEDULE') {
      resultHeading.current?.focus();
      return;
    }
    const minutes = durationChoice === 'custom' ? customDuration.hours * 60 + customDuration.minutes : durationChoice;
    if (minutes === 0) {
      setDurationError('소요 시간을 30분 이상으로 골라 주세요.');
      return;
    }
    setClarifyChoice(null);
    setClarifyCreateAttempted(false);
    submit();
  }
  return <section className="hero" aria-labelledby={compact ? undefined : 'composer-title'} aria-label={compact ? '새 일정 추천' : undefined}>
    {!compact && <div className="hero-title-row"><div><div className="section-kicker">A LITTLE PLAN, A BETTER DAY</div>
    <h2 id="composer-title">하고 싶은 일을,<br /><em>딱 맞는 일정</em>으로.</h2><p>편하게 말해 주세요. 내 수업과 선호에 맞춰 시간을 찾아볼게요.</p></div>
    <div className="hero-symbol" aria-hidden="true"><i /><i><TimetableIcon name="check" /></i><i /></div></div>}
    <form className="composer" onSubmit={analyze} aria-busy={action.pending}><label htmlFor="natural-message"><AppIcon name="planner" />어떤 일정을 계획하고 있나요?</label>
      <textarea id="natural-message" rows={2} value={message} onChange={(event) => change(event.target.value)} placeholder="목요일 저녁 7시에 알고리즘 공부를 2시간 하고 싶어." aria-invalid={!!validation} aria-describedby="analysis-help analysis-validation" />
      <fieldset className="composer-duration" aria-describedby="duration-help">
        <legend>소요 시간</legend>
        <div className="duration-options">
          {DURATION_OPTIONS.map((option) => <button key={option} type="button"
            aria-pressed={(durationChoice ?? 60) === option} onClick={() => chooseDuration(option)}>
            {option === 'custom' ? '직접 선택' : `${option / 60}시간`}
          </button>)}
        </div>
        {durationChoice === 'custom' && <div className="duration-selects">
          <select aria-label="시간" value={customDuration.hours} aria-invalid={!!durationError}
            aria-describedby={durationError ? 'duration-error' : undefined}
            onChange={(event) => changeCustomDuration(Number(event.target.value), customDuration.minutes)}>
            {HOUR_OPTIONS.map((hour) => <option key={hour} value={hour}>{hour}시간</option>)}
          </select>
          <select aria-label="분" value={customDuration.minutes} aria-invalid={!!durationError}
            aria-describedby={durationError ? 'duration-error' : undefined}
            onChange={(event) => changeCustomDuration(customDuration.hours, Number(event.target.value))}>
            {MINUTE_OPTIONS.map((minute) => <option key={minute} value={minute}>{minute}분</option>)}
          </select>
        </div>}
        <p id="duration-help" className="duration-help" aria-live="polite">
          {durationChoice === null ? '시간을 정하지 않으면 기본 1시간이에요. 문장에 소요 시간을 적으면 그 시간을 쓸게요.'
            : durationChoice === 'custom' ? '걸리는 시간과 분을 골라 주세요. 문장에 다른 시간이 있어도 여기서 고른 시간을 쓸게요.'
            : `문장에 다른 시간이 있어도 선택한 ${durationChoice / 60}시간으로 계획할게요.`}
        </p>
        {durationError && <p className="field-error" id="duration-error" role="alert">{durationError}</p>}
      </fieldset>
      <div className="composer-footer"><span id="analysis-help" className="small">{message.length}/500자 · AI가 조건을 분석하고 할 일을 저장한 뒤 알맞은 시간을 찾아요.</span>
        <button className="btn btn-primary" type="submit" disabled={action.pending}>{action.pending ? '일정을 분석하고 있어요…' : '추천 시간 찾기'}<TimetableIcon name="next" /></button></div>
      <p id="analysis-validation" className="field-error" role={validation ? 'alert' : undefined}>{validation}</p>
    </form>
    {action.pending && <p role="status">일정 요청을 분석하고 있어요.</p>}
    {failure && <div className="notice error" role="alert"><div><strong>{failure.title}</strong><p>{failure.message}</p>{failure.uncertain && <a className="link-btn" href="/#planner">저장한 할 일 확인하기</a>}</div></div>}
    {action.data?.kind === 'RESCHEDULE' && reschedule && <RescheduleTargetFlow
      analysis={reschedule} result={targetLookup.data} pending={targetLookup.pending} failed={!!targetLookup.error}
      selected={selectedTarget} page={targetPage} compact={compact} headingRef={resultHeading}
      previewLoading={preview.pending} previewStale={preview.data?.kind === 'stale'} previewFailed={!!preview.error}
      onResolveDate={resolveAmbiguousDate} onRetry={() => searchTargets(reschedule.target, targetPage)}
      onSelect={(candidate) => { preview.discardReadOnlyRequest(); setSelectedTarget(candidate); }}
      onConfirm={openPreview} onPage={(page) => searchTargets(reschedule.target, page)}
      onEdit={() => document.getElementById('natural-message')?.focus()}
    />}
    {preview.data?.kind === 'ready' && <RescheduleDialog key={preview.data.task.id}
      task={preview.data.task} sync={preview.data.sync} api={taskApi}
      currentStart={preview.data.currentStart} currentEnd={preview.data.currentEnd}
      naturalDraft={{ startAt: preview.data.startAt }}
      onAttempt={() => { attemptedMove.current = true; }}
      onClose={closePreview}
      fallbackFocus={() => (successMessage.current ?? resultHeading.current)?.focus()}
      onChanged={() => {
        if (preview.data?.kind !== 'ready') return;
        setChangedTaskId(preview.data.task.id);
        preview.discardReadOnlyRequest();
        setReschedule(null);
        targetLookup.discardReadOnlyRequest();
        onScheduleRefresh?.();
      }}
    />}
    {changedTaskId !== null && <div className="notice success" role="status">
      <div><p ref={successMessage} tabIndex={-1}>일정 시간을 변경했어요. Google Calendar에도 반영됐어요.</p>
        <a className="link-btn" href={`/#planner?taskId=${changedTaskId}`}>변경한 일정 보기</a>
      </div>
    </div>}
    {action.data?.kind === 'CLARIFY' && (clarifyChoice === 'RESCHEDULE'
      ? <RescheduleGuidance compact={compact} headingRef={resultHeading} />
      : clarifyCreateAttempted
        ? <div className="notice warn planner-intent-guidance" role="status"><div><strong ref={resultHeading} tabIndex={-1}>새 일정 내용을 조금 더 알려주세요</strong><p>새 일정으로 추천할 활동과 날짜·시간 조건을 문장에 함께 적어 주세요.</p><div className="actions"><button type="button" className="btn btn-secondary" onClick={() => document.getElementById('natural-message')?.focus()}>입력 다시 보기</button></div></div></div>
        : <div className="notice planner-intent-guidance" role="status"><div><strong ref={resultHeading} tabIndex={-1}>어떤 작업을 원하시나요?</strong><p>새 일정을 추천받거나, 이미 확정한 일정의 시간을 변경할 수 있어요.</p><div className="actions"><button type="button" className="btn btn-secondary" onClick={() => submit('CREATE')}>새 일정으로 추천받기</button><button type="button" className="btn btn-primary" onClick={() => setClarifyChoice('RESCHEDULE')}>기존 일정 시간 변경하기</button></div></div></div>)}
    {action.data?.kind === 'UNSUPPORTED' && <div className="notice warn planner-intent-guidance" role="status"><div><strong ref={resultHeading} tabIndex={-1}>이 요청은 아직 지원하지 않아요</strong><p>새 일정을 추천받거나, 확정된 일정에서 시간을 직접 변경해 주세요.</p><div className="actions"><button type="button" className="btn btn-secondary" onClick={() => document.getElementById('natural-message')?.focus()}>문장 수정하기</button></div></div></div>}
    <div className="hero-bottom"><TimetableIcon name="info" />내가 선택하기 전에는 일정이 확정되지 않아요</div>
  </section>;
}

function RescheduleGuidance({ compact, headingRef }: { compact: boolean; headingRef: React.RefObject<HTMLHeadingElement | null> }) {
  return <div className="notice planner-intent-guidance" role="status"><div><strong ref={headingRef} tabIndex={-1}>기존 일정의 시간을 변경하려는 요청으로 이해했어요</strong><p>확정된 일정에서 변경할 일정을 선택해 주세요. 기존 소요 시간은 그대로 유지돼요.</p><div className="actions">{compact
    ? <button type="button" className="btn btn-primary" onClick={() => focusConfirmedSchedules()}>확정된 일정 보기</button>
    : <a className="btn btn-primary" href="/#home">확정된 일정 보기</a>}</div></div></div>;
}

function RescheduleTargetFlow({ analysis, result, pending, failed, selected, page, compact, headingRef,
  previewLoading, previewStale, previewFailed, onResolveDate, onRetry, onSelect, onConfirm, onPage, onEdit }: {
  analysis: RescheduleAnalysis; result: RescheduleTargets | null; pending: boolean; failed: boolean;
  selected: RescheduleTargetCandidate | null; page: number; compact: boolean; headingRef: React.RefObject<HTMLHeadingElement | null>;
  previewLoading: boolean; previewStale: boolean; previewFailed: boolean;
  onResolveDate: (role: 'target' | 'change') => void; onRetry: () => void; onSelect: (candidate: RescheduleTargetCandidate) => void;
  onConfirm: (candidate: RescheduleTargetCandidate) => void; onPage: (page: number) => void; onEdit: () => void;
}) {
  if (analysis.ambiguousDate) return <div className="notice planner-intent-guidance" role="status"><div>
    <strong ref={headingRef} tabIndex={-1}>‘{formatDate(analysis.ambiguousDate)}’은 어떤 날짜인가요?</strong>
    <p>요청하신 새 시간은 {changeSummary(analysis.change)}이에요.</p>
    <div className="actions">
      <button type="button" className="btn btn-secondary" onClick={() => onResolveDate('target')}>그날 예정된 {analysis.target.title ?? '일정'}을 변경할래요</button>
      <button type="button" className="btn btn-primary" onClick={() => onResolveDate('change')}>{analysis.target.title ?? '일정'}을 그날로 옮길래요</button>
    </div>
  </div></div>;
  if (!analysis.target.title && !analysis.target.date) return <RescheduleGuidance compact={compact} headingRef={headingRef} />;
  if (pending) return <p role="status">변경할 일정을 찾고 있어요.</p>;
  if (failed) return <div className="notice error planner-intent-guidance" role="alert"><div>
    <strong ref={headingRef} tabIndex={-1}>변경할 일정을 불러오지 못했어요</strong><p>분석 결과는 유지했어요. 다시 찾아볼 수 있어요.</p>
    <div className="actions"><button type="button" className="btn btn-secondary" onClick={onRetry}>일정 다시 찾기</button></div>
  </div></div>;
  if (!result) return null;
  if (result.candidates.length === 0) return <div className="notice planner-intent-guidance" role="status"><div>
    <strong ref={headingRef} tabIndex={-1}>{page > 0 ? '더 이상 표시할 일정이 없어요' : result.hasPendingChange ? '확인 중인 일정 변경이나 취소가 있어요' : '변경할 일정을 찾지 못했어요'}</strong><p>{page > 0 ? '앞에서 확인한 일정 목록으로 돌아가 다시 선택할 수 있어요.' : result.hasPendingChange ? '확정된 일정에서 기존 처리 결과를 먼저 확인해 주세요.' : `${targetSummary(analysis.target)} 조건에 맞는 변경 가능한 확정 일정을 찾지 못했어요.`}</p>
    <div className="actions">{page > 0 && <button type="button" className="btn btn-secondary" onClick={() => onPage(page - 1)}>이전 일정 보기</button>}<button type="button" className="btn btn-secondary" onClick={onEdit}>입력 수정하기</button>{compact
      ? <button type="button" className="btn btn-primary" onClick={focusConfirmedSchedules}>확정된 일정 보기</button>
      : <a className="btn btn-primary" href="/#home">확정된 일정 보기</a>}</div>
  </div></div>;
  const onlyCandidate = result.candidates.length === 1 ? result.candidates[0] : null;
  return <section className="reschedule-targets" aria-labelledby="reschedule-targets-title">
    <div className="reschedule-target-heading"><div><h3 id="reschedule-targets-title" ref={headingRef} tabIndex={-1}>변경할 일정을 선택해 주세요</h3><p>요청하신 변경 내용은 {changeSummary(analysis.change)}이에요. 현재 소요 시간은 그대로 유지돼요.</p></div><span className="badge">{result.total}개</span></div>
    {result.hasPendingChange && <p className="reschedule-target-warning" role="status">확인 중인 일정 변경이나 취소가 있어요. 아래 일정은 별도로 선택할 수 있어요.</p>}
    {onlyCandidate ? <div className="reschedule-target-list"><div className="reschedule-target-card">
      <span><strong>{onlyCandidate.title}</strong><small>{formatCandidateRange(onlyCandidate)} · {onlyCandidate.durationMinutes}분</small></span>
    </div></div> : <fieldset className="reschedule-target-list"><legend className="sr-only">변경할 일정</legend>
      {result.candidates.map((candidate) => <label key={candidate.taskId} className="reschedule-target-card" data-selected={selected?.taskId === candidate.taskId}>
        <input type="radio" name="reschedule-target" value={candidate.taskId} checked={selected?.taskId === candidate.taskId} onChange={() => onSelect(candidate)} />
        <span><strong>{candidate.title}</strong><small>{formatCandidateRange(candidate)} · {candidate.durationMinutes}분</small></span>
      </label>)}
    </fieldset>}
    <div className="reschedule-target-actions">
      {page > 0 && <button type="button" className="btn btn-secondary" onClick={() => onPage(page - 1)}>이전 일정 보기</button>}
      {(page + 1) * 5 < result.total && <button type="button" className="btn btn-secondary" onClick={() => onPage(page + 1)}>다음 일정 더 보기</button>}
      <button type="button" className="btn btn-primary" disabled={previewLoading || previewStale || (!onlyCandidate && !selected)}
        aria-describedby="reschedule-target-selection-help" onClick={() => {
          const candidate = onlyCandidate ?? selected;
          if (candidate) onConfirm(candidate);
        }}>변경 내용 확인</button>
    </div>
    <p id="reschedule-target-selection-help" className="small">일정을 선택해도 시간은 바뀌지 않아요.</p>
    {previewLoading && <p role="status">현재 일정 정보를 확인하고 있어요.</p>}
    {previewFailed && <p role="alert">변경 내용을 불러오지 못했어요. 다시 시도해 주세요.</p>}
    {previewStale && <div className="notice warn">
      <p role="alert">다른 곳에서 일정 상태가 바뀌었어요. 다시 선택해 주세요.</p>
      <button type="button" className="btn btn-secondary" onClick={onRetry}>일정 다시 찾기</button>
    </div>}
  </section>;
}

async function readReschedulePreview(
  api: TaskReadApi,
  candidate: RescheduleTargetCandidate,
  change: RescheduleAnalysis['change'],
): Promise<ReschedulePreview> {
  const [task, history] = await Promise.all([api.read(candidate.taskId), api.history(candidate.taskId)]);
  const currentStart = task.scheduledStartAt;
  const currentEnd = task.scheduledEndAt;
  if (task.status !== 'SCHEDULED' || !currentStart || !currentEnd
    || task.title !== candidate.title || task.durationMinutes !== candidate.durationMinutes
    || localDateTimeKey(currentStart) !== localDateTimeKey(candidate.currentStartAt)
    || localDateTimeKey(currentEnd) !== localDateTimeKey(candidate.currentEndAt)
    || Date.parse(`${currentStart}+09:00`) <= Date.now()) {
    return { kind: 'stale' };
  }
  const active = history.filter((item) =>
    (item.status === 'SYNCED' || item.status === 'CANCEL_PENDING')
    && localDateTimeKey(item.rescheduledStartAt ?? item.recommendedStartAt) === localDateTimeKey(currentStart)
    && localDateTimeKey(item.rescheduledEndAt ?? item.recommendedEndAt) === localDateTimeKey(currentEnd));
  const sync = active[0];
  if (active.length !== 1 || sync.status !== 'SYNCED' || sync.pendingRescheduleStartAt
    || (sync.scheduleRevision ?? null) !== candidate.scheduleRevision) {
    return { kind: 'stale' };
  }

  let startAt: string | null = null;
  if (change.relativeMinutes !== null) {
    startAt = shiftLocalMinutes(currentStart, change.relativeMinutes);
  } else if (change.date || change.startTime) {
    startAt = `${change.date ?? currentStart.slice(0, 10)}T${change.startTime ?? currentStart.slice(11, 16)}`;
  }
  return { kind: 'ready', task, sync, currentStart, currentEnd, startAt: validLocalDateTime(startAt) ? startAt : null };
}

function targetSummary(target: RescheduleTarget) {
  return [target.title && `‘${target.title}’`, target.date && formatDate(target.date), target.startTime && formatTime(target.startTime)].filter(Boolean).join(' ');
}

function changeSummary(change: RescheduleAnalysis['change']) {
  if (change.relativeMinutes !== null) return `기존 시작 시간에서 ${Math.abs(change.relativeMinutes)}분 ${change.relativeMinutes > 0 ? '늦게' : '일찍'}`;
  return [change.date && formatDate(change.date), change.startTime && formatTime(change.startTime)].filter(Boolean).join(' ') || '새 시간 확인 필요';
}

function formatDate(value: string) {
  const date = new Date(`${value}T00:00:00`);
  return `${date.getMonth() + 1}월 ${date.getDate()}일 (${['일', '월', '화', '수', '목', '금', '토'][date.getDay()]})`;
}

function formatTime(value: string) {
  const [hourText, minute] = value.slice(0, 5).split(':'); const hour = Number(hourText);
  return `${hour < 12 ? '오전' : '오후'} ${hour % 12 || 12}:${minute}`;
}

function formatDateTime(value: string) {
  const [date, time] = value.split('T');
  return `${formatDate(date)} ${formatTime(time)}`;
}

function formatCandidateRange(candidate: RescheduleTargetCandidate) {
  const startDate = candidate.currentStartAt.slice(0, 10);
  const [endDate, endTime] = candidate.currentEndAt.split('T');
  const formattedEnd = startDate === endDate ? formatTime(endTime) : formatDateTime(candidate.currentEndAt);
  return `${formatDateTime(candidate.currentStartAt)} ~ ${formattedEnd}`;
}

function focusConfirmedSchedules() {
  const section = document.getElementById('confirmed-schedules');
  section?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  document.getElementById('scheduled-title')?.focus();
}

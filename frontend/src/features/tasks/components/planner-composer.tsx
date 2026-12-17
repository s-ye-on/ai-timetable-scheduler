import { useEffect, useMemo, useRef, useState } from 'react';
import { AppIcon } from '@/app/components/app-icon';
import { TimetableIcon } from '@/features/timetable/components/timetable-icon';
import type { TaskReadClient } from '@/features/tasks/task.types';
import { TaskPlanningApi } from '@/features/tasks/api/task-planning.api';
import type { NaturalLanguageSubmission } from '@/features/tasks/api/task-planning.api';
import { usePlannerAction } from '@/features/tasks/hooks/use-planner-action';
import { plannerError } from '@/features/tasks/planner-error';

const DURATION_OPTIONS = [60, 120, 180, 'custom'] as const;
const HOUR_OPTIONS = Array.from({ length: 24 }, (_, hour) => hour);
const MINUTE_OPTIONS = [0, 30];
type DurationChoice = (typeof DURATION_OPTIONS)[number];

export function PlannerComposer({ client, onTaskCreated, compact = false }: {
  client: TaskReadClient; onTaskCreated: (taskId: number) => void; compact?: boolean;
}) {
  const api = useMemo(() => new TaskPlanningApi(client), [client]);
  const [message, setMessage] = useState(''); const [validation, setValidation] = useState('');
  const [durationChoice, setDurationChoice] = useState<DurationChoice | null>(null);
  const [customDuration, setCustomDuration] = useState({ hours: 1, minutes: 0 });
  const [durationError, setDurationError] = useState('');
  const [clarifyChoice, setClarifyChoice] = useState<'CREATE' | 'RESCHEDULE' | null>(null);
  const [clarifyCreateAttempted, setClarifyCreateAttempted] = useState(false);
  const resultHeading = useRef<HTMLHeadingElement>(null);
  const action = usePlannerAction<NaturalLanguageSubmission>(); const failure = action.error ? plannerError(action.error, 'analysis') : null;
  useEffect(() => {
    if (action.data && action.data.kind !== 'CREATED') resultHeading.current?.focus();
  }, [action.data, clarifyChoice]);
  function resetResult() {
    setClarifyChoice(null);
    setClarifyCreateAttempted(false);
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
    void action.run(() => api.submit(message, minutes ?? undefined, requestedOperation), (result) => {
      if (result.kind === 'CREATED') onTaskCreated(result.task.id);
    });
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
    {action.data?.kind === 'RESCHEDULE' && <RescheduleGuidance compact={compact} headingRef={resultHeading} />}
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

function focusConfirmedSchedules() {
  const section = document.getElementById('confirmed-schedules');
  section?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  document.getElementById('scheduled-title')?.focus();
}

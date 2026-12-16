import { useCallback, useEffect, useRef, useState } from 'react';
import type { RecommendationRead, TaskRead } from '@/features/tasks/task.types';
import { TaskReadApi, currentSync } from '@/features/tasks/api/task-read.api';
import { TaskRescheduleAction } from '@/features/tasks/components/task-reschedule';
import { useRemoteRead } from '@/shared/hooks/use-remote-read';

export function TaskSyncQuery({ api, task, onCanceled, onRescheduled, onRefresh }: { api: TaskReadApi; task: TaskRead; onCanceled?: () => void; onRescheduled?: () => void; onRefresh?: () => void }) {
  const request = useCallback(() => api.history(task.id), [api, task.id]);
  const history = useRemoteRead(request);
  const current = history.data && !history.loading && !history.error ? currentSync(task, history.data) : null;
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const inFlight = useRef(false);
  const active = useRef(false);
  useEffect(() => {
    active.current = true;
    return () => { active.current = false; };
  }, []);

  async function cancel() {
    if (inFlight.current || (current?.status !== 'SYNCED' && current?.status !== 'CANCEL_PENDING')) return;
    inFlight.current = true;
    setBusy(true);
    setConfirming(false);
    setError('');
    try {
      await api.cancelScheduled(task.id);
      if (active.current) onCanceled?.();
    } catch (failure) {
      // 서버가 이미 취소를 완료한 뒤 브라우저가 응답을 못 받았을 수 있다.
      if (!active.current) return;
      const latest = await api.read(task.id).catch(() => null);
      if (!active.current) return;
      if (latest?.status === 'CANCELED') {
        onCanceled?.();
        return;
      }
      const code = (failure as { code?: string } | null)?.code;
      setError(code === 'GOOGLE_CALENDAR_CANCELLATION_ACCOUNT_MISMATCH'
        ? '일정을 등록했던 Google 계정을 다시 연결해 주세요.'
        : '취소 완료를 확인하지 못했어요. Google Calendar와 연결 상태를 확인해 주세요.');
      history.refresh();
    } finally {
      inFlight.current = false;
      if (active.current) setBusy(false);
    }
  }

  return <><TaskSyncBadge task={task} history={history.data} loading={history.loading} error={history.error} />
  <div className="confirmed-actions">
    {history.error && <button type="button" className="link-btn" onClick={history.refresh}>Calendar 상태 다시 확인</button>}
    {onRescheduled && onRefresh && current && !busy && !confirming
      && <TaskRescheduleAction task={task} sync={current} api={api} onChanged={onRescheduled} onRefresh={onRefresh} />}
    {onCanceled && <>
      {error && <p role="alert">{error}</p>}
      {busy && <p role="status">취소 결과를 확인 중이에요.</p>}
      {!busy && current?.status === 'CANCEL_PENDING' && <button type="button" className="link-btn" onClick={cancel}>일정 취소 다시 확인</button>}
      {!busy && current?.status === 'SYNCED' && !current.pendingRescheduleStartAt && (confirming
        ? <div role="group" aria-label="일정 취소 확인">
          <p>Google Calendar에서 이 일정을 삭제하고, Campus Planner의 할 일도 취소할까요?</p>
          <button type="button" className="link-btn" onClick={cancel}>취소 확정</button>
          <button type="button" className="link-btn" onClick={() => setConfirming(false)}>일정 유지</button>
        </div>
        : <button type="button" className="link-btn" onClick={() => setConfirming(true)}>일정 취소</button>)}
    </>}
  </div></>;
}
export function TaskSyncBadge({ task, history, loading = false, error }: {
  task: TaskRead; history: RecommendationRead[] | null; loading?: boolean; error?: unknown;
}) {
  const current = history ? currentSync(task, history) : null;
  const label = loading ? 'Calendar 상태 확인 중' : error ? 'Calendar 상태 조회 실패' : current?.pendingRescheduleStartAt ? '시간 변경 확인 필요' : current?.status === 'SYNCED' ? 'Google Calendar 동기화 완료'
    : current?.status === 'SYNC_FAILED' ? current.syncRetryable ? 'Calendar 동기화 실패 · 재시도 가능' : 'Calendar 동기화 확인 필요'
    : current?.status === 'CANCEL_PENDING' ? '일정 취소 확인 필요'
    : current?.status === 'CANCELED' ? '일정 취소 완료'
    : current?.status === 'SELECTED' ? 'Calendar 동기화 결과 확인 필요' : 'Calendar 동기화 확인 필요';
  return <span className={`badge ${current?.status === 'SYNCED' && !current.pendingRescheduleStartAt && !error && !loading ? 'success' : 'warning'}`}>{label}</span>;
}

import { useState } from 'react';
import { AppIcon } from '@/app/components/app-icon';
import { hasScheduleTime } from '@/features/home/home-schedule';
import type { TaskReadApi } from '@/features/tasks/api/task-read.api';
import { TaskSyncQuery } from '@/features/tasks/components/task-sync-badge';
import { seoulToday, taskDateLabel, taskTimeLabel } from '@/features/tasks/task-time';
import type { TaskRead } from '@/features/tasks/task.types';
import { TimetableIcon } from '@/features/timetable/components/timetable-icon';
import { RemoteReadNotice } from '@/shared/components/remote-read-notice';
import type { useRemoteRead } from '@/shared/hooks/use-remote-read';

const seoulWeekday = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', weekday: 'long' });

export function ScheduledTasks({ api, query, now }: {
  api: TaskReadApi;
  query: ReturnType<typeof useRemoteRead<{ tasks: TaskRead[]; loadedAt: number }>>;
  now: Date;
}) {
  const [notice, setNotice] = useState('');
  const [showPast, setShowPast] = useState(false);
  const today = seoulToday(now);
  const tomorrow = seoulToday(new Date(now.getTime() + 86_400_000));
  const upcoming: TaskRead[] = [];
  const past: TaskRead[] = [];
  const snapshot = query.data;
  // Keep each row in the same list until refresh so clock ticks cannot interrupt its actions.
  for (const task of snapshot?.tasks ?? []) {
    if (snapshot && hasScheduleTime(task) && Date.parse(`${task.scheduledEndAt}+09:00`) <= snapshot.loadedAt) {
      past.push(task);
    } else {
      upcoming.push(task);
    }
  }

  function refresh(message: string) {
    setNotice(message);
    query.refresh();
  }

  function renderTask(task: TaskRead) {
    const start = task.scheduledStartAt;
    const end = task.scheduledEndAt;
    const date = start?.slice(0, 10);
    const dayLabel = date === today ? '오늘' : date === tomorrow ? '내일' :
      start ? seoulWeekday.format(new Date(`${start}+09:00`)) : '';
    const hours = Math.floor(task.durationMinutes / 60);
    const minutes = task.durationMinutes % 60;
    const duration = [hours && `${hours}시간`, minutes && `${minutes}분`].filter(Boolean).join(' ');

    return <li className="confirmed-row" key={task.id}>
      {date ? <time className="confirmed-date" dateTime={date} aria-label={taskDateLabel(date)}
        aria-current={date === today ? 'date' : undefined}>
        {date.slice(5).replace('-', '.')}<small>{dayLabel}</small>
      </time> : <span className="confirmed-date">미정</span>}
      <a className="confirmed-name" href={`/#planner?taskId=${task.id}`}>{task.title}</a>
      <div className="confirmed-time">
        {start && end ? <>
          <strong>{taskTimeLabel(start)}–{taskTimeLabel(end)}</strong>
          <small>{start.slice(0, 10) !== end.slice(0, 10) && `${taskDateLabel(end)} 종료 · `}{duration}</small>
        </> : <small>확정 날짜·시간을 다시 확인해 주세요.</small>}
      </div>
      <TaskSyncQuery task={task} api={api} onRefresh={query.refresh}
        onRescheduled={() => refresh('일정 시간을 변경했어요.')}
        onCanceled={() => refresh('일정을 취소했어요.')} />
    </li>;
  }

  return <section id="confirmed-schedules" className="card confirmed-schedules" aria-labelledby="scheduled-title">
    <div className="confirmed-header">
      <h2 id="scheduled-title" tabIndex={-1}>확정된 일정</h2>
      {query.data && <span className="badge">{upcoming.length}개</span>}
      {query.data && <button type="button" className="link-btn confirmed-refresh"
        aria-label="일정 목록 새로고침" onClick={() => refresh('')}>
        <AppIcon name="refresh" />새로고침
      </button>}
    </div>
    <RemoteReadNotice {...query} label="확정된 일정을" onRetry={query.refresh} />
    {notice && <p className="confirmed-notice" role="status">{notice}</p>}
    {snapshot && (snapshot.tasks.length ? <>
      {upcoming.length > 0 ? <ul aria-label="다가오는 일정">{upcoming.map(renderTask)}</ul> :
        <p className="confirmed-empty">다가오는 확정 일정이 없어요.</p>}
      {past.length > 0 && <details className="confirmed-past" open={showPast}
        onToggle={event => setShowPast(event.currentTarget.open)}>
        <summary><AppIcon name="history" />지난 일정 <strong>{past.length}개</strong><TimetableIcon name="next" /></summary>
        <ul aria-label="지난 일정" hidden={!showPast}>{[...past].reverse().map(renderTask)}</ul>
      </details>}
    </> : <div className="empty">
      <span className="empty-symbol"><AppIcon name="timetable" /></span>
      <h3>아직 확정된 일정이 없어요</h3>
      <p>일정 추천에서 저장한 할 일을 열고 시간을 확인해 보세요.</p>
      <a className="link-btn" href="/#planner">저장한 할 일 보기<TimetableIcon name="next" /></a>
    </div>)}
  </section>;
}

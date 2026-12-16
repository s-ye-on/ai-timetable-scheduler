import { useCallback, useEffect, useMemo, useState } from 'react';
import type { UserProfile } from '@/features/auth/types/auth.types';
import type { Preference, SettingsClient } from '@/features/preferences/preference.types';
import { PERIOD_LABELS } from '@/features/preferences/preference.types';
import { PreferenceApi, preferenceDisplayTime } from '@/features/preferences/api/preference.api';
import { CalendarApi } from '@/features/calendar/api/calendar.api';
import { TimetableApi } from '@/features/timetable/api/timetable.api';
import { TaskReadApi, scheduledTasks } from '@/features/tasks/api/task-read.api';
import { taskDateLabel, taskTimeLabel, seoulToday } from '@/features/tasks/task-time';
import { TaskSyncQuery } from '@/features/tasks/components/task-sync-badge';
import { PlannerComposer } from '@/features/tasks/components/planner-composer';
import { HomeClassDetail, HomeTimetable } from '@/features/home/components/home-timetable';
import { HomeSchedule } from '@/features/home/components/home-schedule';
import type { TaskRead } from '@/features/tasks/task.types';
import { useRemoteRead } from '@/shared/hooks/use-remote-read';
import { RemoteReadNotice } from '@/shared/components/remote-read-notice';
import { AppIcon } from '@/app/components/app-icon';
import { TimetableIcon } from '@/features/timetable/components/timetable-icon';

export function HomePage({ client, profile, onTaskCreated }: {
  client: SettingsClient; profile: UserProfile; onTaskCreated: (taskId: number) => void;
}) {
  const [now, setNow] = useState(() => new Date());
  useEffect(() => { const timer = window.setInterval(() => setNow(new Date()), 60000); return () => window.clearInterval(timer); }, []);
  const apis = useMemo(() => ({ tasks: new TaskReadApi(client), timetable: new TimetableApi(client), preferences: new PreferenceApi(client), calendar: new CalendarApi(client) }), [client]);
  const loadSlots = useCallback(() => apis.timetable.list(), [apis]);
  const loadScheduled = useCallback(async () => scheduledTasks(await apis.tasks.list()), [apis]);
  const loadPreferences = useCallback(() => apis.preferences.read(), [apis]);
  const loadCalendar = useCallback(() => apis.calendar.status(), [apis]);
  const slots = useRemoteRead(loadSlots);
  const scheduled = useRemoteRead(loadScheduled);
  const preferences = useRemoteRead(loadPreferences);
  const calendar = useRemoteRead(loadCalendar);
  const [detailId, setDetailId] = useState<number | null>(null);
  const [weekly, setWeekly] = useState(false);
  const date = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', year: 'numeric', month: 'long', day: 'numeric', weekday: 'long' }).format(now);
  return <div className="home-page planning-ui"><div className="page-heading"><div className="home-greeting"><span className="greeting-dot" aria-hidden="true" /><div>
    <h1>{profile.name}님, 오늘도 나답게.</h1><p>수업도, 하고 싶은 일도. 나에게 맞는 속도로 계획해요.</p></div></div><time className="date-label" dateTime={seoulToday(now)}><AppIcon name="timetable" />{date}</time></div>
    <div className={`home-planning${weekly ? ' show-week' : ''}`}>
      <PlannerComposer compact client={client} onTaskCreated={onTaskCreated} />
      <HomeSchedule today={seoulToday(now)} slots={slots} scheduled={scheduled} onClass={setDetailId}
        weekly={weekly} onWeekly={setWeekly} />
      <HomeCalendar query={calendar} />
    </div>
    <div className="home-grid"><HomeTimetable query={slots} now={now} onClass={setDetailId} /><aside className="right-rail">
      <ScheduledTasks api={apis.tasks} query={scheduled} />
      <PreferenceSummary query={preferences} />
    </aside></div>
    {detailId !== null && <HomeClassDetail key={detailId} api={apis.timetable} id={detailId} onClose={() => setDetailId(null)} />}
  </div>;
}
function ScheduledTasks({ api, query }: { api: TaskReadApi; query: ReturnType<typeof useRemoteRead<TaskRead[]>> }) {
  const [scheduleNotice, setScheduleNotice] = useState('');
  const tasks = query.data ?? [];
  return <section className="card rail-card" aria-labelledby="scheduled-title"><div className="rail-title"><h2 id="scheduled-title">확정된 일정</h2><span className="tiny">시간순</span></div>
    <RemoteReadNotice {...query} label="확정된 일정을" onRetry={query.refresh} />
    {scheduleNotice && <p role="status">{scheduleNotice}</p>}
    {query.data && (tasks.length ? <><ul className="task-list scheduled-task-list">{tasks.map((task) => <li className="task-row" key={`${task.id}:${query.attempt}:${task.scheduledStartAt}:${task.scheduledEndAt}`}>
      <span className="task-symbol color-blue"><AppIcon name="timetable" /></span><div className="task-text"><a href={`/#planner?taskId=${task.id}`}>
        <strong>{task.title}</strong>{task.scheduledStartAt && task.scheduledEndAt ? <><p>{taskDateLabel(task.scheduledStartAt)}</p><p>{taskTimeLabel(task.scheduledStartAt)}–{taskTimeLabel(task.scheduledEndAt)}{task.scheduledStartAt.slice(0, 10) !== task.scheduledEndAt.slice(0, 10) && ` (${taskDateLabel(task.scheduledEndAt)} 종료)`}</p></> : <p>확정 날짜·시간을 다시 확인해 주세요.</p>}</a>
        <span className="badge neutral">일정 확정됨</span><TaskSyncQuery task={task} api={api} onRefresh={query.refresh}
          onRescheduled={() => { setScheduleNotice('일정 시간을 변경했어요.'); query.refresh(); }}
          onCanceled={() => { setScheduleNotice('일정을 취소했어요.'); query.refresh(); }} />
      </div></li>)}</ul><button type="button" className="link-btn" onClick={query.refresh}>일정 목록 새로고침</button></> : <div className="empty"><span className="empty-symbol"><AppIcon name="timetable" /></span>
      <h3>아직 확정된 일정이 없어요</h3><p>일정 추천에서 저장한 할 일을 열고 시간을 확인해 보세요.</p><a className="link-btn" href="/#planner">저장한 할 일 보기<TimetableIcon name="next" /></a></div>)}
  </section>;
}
function HomeCalendar({ query }: { query: ReturnType<typeof useRemoteRead<boolean>> }) {
  return <section className="card home-calendar-status" aria-label="Google Calendar 연결 상태">
    <div className="od-row connection-heading">
      <span className="connection-symbol"><AppIcon name="timetable" /></span>
      <div className="od-field"><strong className="connection-title">Google Calendar</strong>
        <span className="small muted">{query.loading ? '연결 상태 확인 중' : query.error ? '연결 상태 확인 필요' : query.data ? '연결됨' : '아직 연결하지 않았어요'}</span>
      </div>
      {!query.loading && !query.error && (query.data
        ? <button className="btn btn-secondary" type="button" onClick={query.refresh}>연결 상태 새로고침</button>
        : <a className="btn btn-secondary" aria-label="Google Calendar 연결하기" href="/#onboarding/2?mode=manage&returnTo=home">연결하기</a>)}
    </div>
    {!!query.error && <RemoteReadNotice {...query} label="Calendar 상태를" onRetry={query.refresh} />}
    {query.data !== null && <p>{query.data ? '최종 등록할 때 Google 일정과 겹치는지 다시 확인해요.'
      : '연결 없이도 분석과 추천은 가능해요. Google 일정 확인과 최종 등록에는 연결이 필요해요.'}</p>}
  </section>;
}
function PreferenceSummary({ query }: { query: ReturnType<typeof useRemoteRead<Preference>> }) {
  const preference = query.data;
  return <div className="card rail-card preference-note"><AppIcon name="settings" /><div><RemoteReadNotice {...query} label="나의 선호를" onRetry={query.refresh} />
    {preference && <p>내 선호 · {PERIOD_LABELS[preference.preferredTimeRange]}<br />{preferenceDisplayTime(preference.scheduleStartTime)}–{preferenceDisplayTime(preference.scheduleEndTime)} · 여유 {preference.minimumGapMinutes}분</p>}
    <a href="/#onboarding/2?mode=manage&returnTo=home">선호 설정 살펴보기</a></div></div>;
}

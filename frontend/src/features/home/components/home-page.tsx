import { useCallback, useEffect, useMemo, useState } from 'react';
import type { UserProfile } from '@/features/auth/types/auth.types';
import type { Preference, SettingsClient } from '@/features/preferences/preference.types';
import { PERIOD_LABELS } from '@/features/preferences/preference.types';
import { PreferenceApi, preferenceDisplayTime } from '@/features/preferences/api/preference.api';
import { CalendarApi } from '@/features/calendar/api/calendar.api';
import { TimetableApi } from '@/features/timetable/api/timetable.api';
import { TaskReadApi, scheduledTasks } from '@/features/tasks/api/task-read.api';
import { seoulToday } from '@/features/tasks/task-time';
import { PlannerComposer } from '@/features/tasks/components/planner-composer';
import { HomeClassDetail } from '@/features/home/components/home-class-detail';
import { HomeSchedule } from '@/features/home/components/home-schedule';
import { ScheduledTasks } from '@/features/home/components/scheduled-tasks';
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
  const loadScheduled = useCallback(async () => {
    const tasks = scheduledTasks(await apis.tasks.list());
    return { tasks, loadedAt: Date.now() };
  }, [apis]);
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
      <PlannerComposer compact client={client} onTaskCreated={onTaskCreated} onScheduleRefresh={scheduled.refresh} />
      <HomeSchedule today={seoulToday(now)} slots={slots} calendar={calendar} api={apis.calendar}
        scheduled={{ ...scheduled, data: scheduled.data?.tasks ?? null }} onClass={setDetailId}
        weekly={weekly} onWeekly={setWeekly} />
      <HomeCalendar query={calendar} />
    </div>
    <div className="home-management">
      <ScheduledTasks api={apis.tasks} query={scheduled} now={now} />
      <PreferenceSummary query={preferences} />
    </div>
    {detailId !== null && <HomeClassDetail key={detailId} api={apis.timetable} id={detailId} onClose={() => setDetailId(null)} />}
  </div>;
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
  return <section className="card home-preference" aria-label="내 선호">
    <RemoteReadNotice {...query} label="나의 선호를" onRetry={query.refresh} />
    <div><AppIcon name="settings" />
      {preference && <p>내 선호 · {PERIOD_LABELS[preference.preferredTimeRange]} · {preferenceDisplayTime(preference.scheduleStartTime)}–{preferenceDisplayTime(preference.scheduleEndTime)} · 여유 {preference.minimumGapMinutes}분</p>}
      <a className="link-btn" href="/#onboarding/2?mode=manage&returnTo=home">선호 설정 살펴보기<TimetableIcon name="next" /></a>
    </div>
  </section>;
}

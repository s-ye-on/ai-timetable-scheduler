import { useCallback, useState } from 'react';
import type { CSSProperties, ReactNode } from 'react';
import { AppIcon } from '@/app/components/app-icon';
import { hasScheduleTime, scheduleWeek, weekBlocks } from '@/features/home/home-schedule';
import type { ScheduleItem } from '@/features/home/home-schedule';
import type { CalendarApi } from '@/features/calendar/api/calendar.api';
import { taskDateLabel } from '@/features/tasks/task-time';
import type { TaskRead } from '@/features/tasks/task.types';
import { TimetableIcon } from '@/features/timetable/components/timetable-icon';
import { weekDates } from '@/features/timetable/components/timetable-week';
import { DAY_LABELS, TIMETABLE_DAYS } from '@/features/timetable/timetable.types';
import type { TimetableSlot } from '@/features/timetable/timetable.types';
import { useRemoteRead } from '@/shared/hooks/use-remote-read';

type ShowClass = (id: number) => void;
interface HomeScheduleProps {
  today: string;
  slots: ReturnType<typeof useRemoteRead<TimetableSlot[]>>;
  scheduled: Pick<ReturnType<typeof useRemoteRead<TaskRead[]>>, 'data' | 'loading' | 'error' | 'refresh' | 'attempt'>;
  calendar: ReturnType<typeof useRemoteRead<boolean>>;
  api: CalendarApi;
  onClass: ShowClass;
  weekly: boolean;
  onWeekly: (weekly: boolean) => void;
}

export function HomeSchedule({ today, slots, scheduled, calendar, api, onClass, weekly, onWeekly }: HomeScheduleProps) {
  const [picked, setPicked] = useState<string | null>(null);
  const date = picked ?? today;
  const reference = new Date(`${date}T00:00:00+09:00`);
  const dates = weekDates(reference, 0);
  const index = dates.indexOf(date);
  const monday = dates[0];
  // 같은 주의 보기 전환은 재사용하고, 연결·확정 일정이 갱신되면 이전 응답을 폐기한다.
  const loadWeek = useCallback(() => calendar.data ? api.events(monday) : Promise.resolve([]),
    [api, monday, calendar.data, calendar.attempt, scheduled.attempt]);
  const google = useRemoteRead(loadWeek);
  const days = scheduleWeek(dates, slots.data ?? [], scheduled.data ?? [], google.data ?? []);
  const { items, allDay } = days[index];
  const count = items.length + allDay.length;
  const incomplete = scheduled.data?.some(task => !hasScheduleTime(task));
  const ready = slots.data !== null && scheduled.data !== null && !incomplete
    && (calendar.data === false || (calendar.data === true && google.data !== null));

  function openDay(day: string) {
    setPicked(day === today ? null : day);
    onWeekly(false);
  }

  function moveWeek(offset: number) {
    setPicked(weekDates(reference, offset)[index]);
  }

  return <section className="card home-schedule timetable-workspace" aria-labelledby="schedule-title">
    <div className="schedule-toolbar">
      <h2 id="schedule-title">나의 일정</h2>
      <button type="button" className="schedule-view" onClick={() => onWeekly(!weekly)}>
        {weekly ? <><TimetableIcon name="book" />일별 보기</> : <><AppIcon name="timetable" />주간 보기</>}
      </button>
      <div className="schedule-nav">
        <button type="button" aria-label="이전 주" onClick={() => moveWeek(-1)}><TimetableIcon name="back" /></button>
        <button type="button" onClick={() => setPicked(null)}>오늘</button>
        <button type="button" aria-label="다음 주" onClick={() => moveWeek(1)}><TimetableIcon name="next" /></button>
      </div>
    </div>
    <div className="schedule-dates" role="group" aria-label="날짜 선택">
      {days.map(({ date: day, items, allDay }, i) => <button type="button" key={day}
        aria-current={day === today ? 'date' : undefined} aria-pressed={day === date}
        aria-label={`${taskDateLabel(day)}${ready ? `, 일정 ${items.length + allDay.length}개` : ''}`}
        onClick={() => openDay(day)}>
        {DAY_LABELS[TIMETABLE_DAYS[i]]}<span>{Number(day.slice(8))}</span>
        <i className={items.length + allDay.length ? 'has-items' : undefined} />
      </button>)}
    </div>
    <div className="schedule-heading" aria-live="polite">
      {weekly ? <strong>{dates[0].slice(0, 4)}년 {taskDateLabel(dates[0])} – {taskDateLabel(dates[6])}</strong>
        : <><strong>{date === today && '오늘, '}{taskDateLabel(date)}</strong>{ready && <span>{count}개 일정</span>}</>}
    </div>
    {(slots.loading || scheduled.loading) && <p role="status">일정을 불러오고 있어요.</p>}
    {calendar.loading && <p role="status">Google 연결 상태를 확인하고 있어요.</p>}
    {!!calendar.error && <p>Google 연결 상태를 확인하지 못했어요.
      <button type="button" onClick={calendar.refresh}>연결 상태 다시 확인</button></p>}
    {calendar.data && google.loading && <p role="status">Google 일정을 불러오고 있어요.</p>}
    {calendar.data && !!google.error && <CalendarNotice error={google.error} retry={google.refresh} check={calendar.refresh} />}
    {!!slots.error && <p>수업 조회 실패 <button type="button" onClick={slots.refresh}>수업 다시 불러오기</button></p>}
    {!!scheduled.error && <p>확정 일정 조회 실패 <button type="button" onClick={scheduled.refresh}>확정 일정 다시 불러오기</button></p>}
    {incomplete && <p>시간을 확인할 수 없는 일정은 아래 확정된 일정 목록에서 확인해 주세요.</p>}
    {weekly ? <WeekGrid days={days} selected={date} onClass={onClass} openDay={openDay} /> :
      count > 0 ? <ul className="schedule-list">
        {allDay.map(item => <li key={item.key} className="schedule-row">
          <span className="schedule-times">종일</span><i className="color-google" />
          <span><strong>{item.title}</strong><ItemNote free={!item.busy} differentTime={item.differentTime} /></span>
          <span className="schedule-kind color-google">Google</span>
        </li>)}
        {items.map(item => <li key={`${item.kind}-${item.id}`}>
          <ScheduleAction item={item} onClass={onClass} className="schedule-row">
            <span className="schedule-times">{item.start}<small>{item.end}</small></span>
            <i className={`color-${item.color}`} />
            <span><strong>{item.title}</strong><ItemNote free={item.free} differentTime={item.differentTime} /></span>
            <span className={`schedule-kind color-${item.color}`}>{item.kind}</span>
          </ScheduleAction>
        </li>)}
      </ul> : ready && <div className="schedule-empty"><AppIcon name="timetable" />이날은 표시할 일정이 없어요.</div>}
    <div className="schedule-note"><TimetableIcon name="info" />{calendar.data
      ? 'Google 기본 캘린더 일정은 읽기 전용으로 표시해요.' : '등록한 수업과 확정된 일정을 표시해요.'}</div>
  </section>;
}

function CalendarNotice({ error, retry, check }: { error: unknown; retry: () => void; check: () => void }) {
  const code = (error as { code?: string }).code;
  if (code === 'GOOGLE_CALENDAR_REAUTH_REQUIRED' || code === 'GOOGLE_CALENDAR_NOT_CONNECTED') {
    return <p role="status">Google Calendar 연결을 다시 확인해 주세요.
      <a href="/#onboarding/2?mode=manage&returnTo=home">Google 다시 연결하기</a>
      <button type="button" onClick={check}>연결 상태 다시 확인</button></p>;
  }
  return <p role="status">Google Calendar 일정을 불러오지 못했어요.
    <button type="button" onClick={retry}>Google 일정 다시 불러오기</button></p>;
}

function ItemNote({ differentTime, free }: { differentTime?: boolean; free?: boolean }) {
  return <>{differentTime && <small>시간 다름</small>}{free && <small>시간 비움</small>}</>;
}

function ScheduleAction({ item, onClass, showDay, children, className, style }: {
  item: ScheduleItem; onClass: ShowClass; showDay?: () => void; children: ReactNode; className: string; style?: CSSProperties;
}) {
  const label = `${item.kind} ${item.title}, ${item.start}–${item.end}`
    + (item.differentTime ? ', 시간 다름' : '') + (item.free ? ', 시간 비움' : '');
  const props = { className, style, 'aria-label': label, title: label };
  if (item.kind === 'Google') return showDay
    ? <button {...props} type="button" aria-label={`${label}, 일별 보기`} onClick={showDay}>{children}</button>
    : <div {...props} role="group">{children}</div>;
  return item.kind === '수업' ? <button type="button" {...props} onClick={() => onClass(item.id)}>{children}</button>
    : <a {...props} href={`/#planner?taskId=${item.id}`}>{children}</a>;
}

function WeekGrid({ days, selected, onClass, openDay }: {
  days: ReturnType<typeof scheduleWeek>; selected: string; onClass: ShowClass; openDay: (date: string) => void;
}) {
  const columns = days.map(day => ({ ...day, blocks: weekBlocks(day.items) }));
  const all = columns.flatMap(day => day.blocks);
  const first = Math.min(9, ...all.map(block => Math.floor(block.start / 60)));
  const last = Math.min(24, Math.max(21, ...all.map(block => Math.ceil(block.end / 60))));
  const hours = Array.from({ length: last - first }, (_, i) => first + i);
  return <div className="schedule-grid" role="group" aria-label="주간 일정">
    {days.some(day => day.allDay.length > 0) && <>
      <span className="schedule-all-day-label">종일</span>
      {days.map(({ date, allDay }) => <div key={date} className="schedule-all-day">
        {allDay.length > 0 && <button type="button" className="color-google" onClick={() => openDay(date)}
          aria-label={`${taskDateLabel(date)} Google 종일 일정 ${allDay.length}개 보기`}>
          <span>{allDay[0].title}</span>{allDay.length > 1 && <small>외 {allDay.length - 1}건</small>}
        </button>}
      </div>)}
    </>}
    <div className="schedule-hours" aria-hidden="true">
      {hours.map(hour => <span key={hour}>{String(hour).padStart(2, '0')}</span>)}
    </div>
    {columns.map(({ date, blocks }) => <div key={date} className="schedule-column" role="group"
      aria-label={taskDateLabel(date)} data-selected={date === selected}>
      {blocks.map(({ item, start, end, column, columns }) => <ScheduleAction key={`${item.kind}-${item.id}`}
        className={`schedule-block color-${item.color}`} item={item} onClass={onClass} showDay={() => openDay(date)}
        style={{ top: `${(start / 60 - first) / hours.length * 100}%`, height: `${(end - start) / 60 / hours.length * 100}%`,
          left: `${column / columns * 100}%`, width: `${100 / columns}%` }}>
        <strong style={{ WebkitLineClamp: end - start >= 125 ? 3 : end - start >= 100 ? 2 : 1 }}>{item.title}</strong>
        {end - start >= 60 && (item.differentTime ? <small>시간 다름</small> : item.free ? <small>시간 비움</small>
          : end - start >= 90 && <small>{item.start}</small>)}
      </ScheduleAction>)}
    </div>)}
  </div>;
}

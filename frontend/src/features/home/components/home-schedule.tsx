import { useState } from 'react';
import type { CSSProperties, ReactNode } from 'react';
import { AppIcon } from '@/app/components/app-icon';
import { hasScheduleTime, scheduleWeek, weekBlocks } from '@/features/home/home-schedule';
import type { ScheduleItem } from '@/features/home/home-schedule';
import { taskDateLabel } from '@/features/tasks/task-time';
import type { TaskRead } from '@/features/tasks/task.types';
import { TimetableIcon } from '@/features/timetable/components/timetable-icon';
import { weekDates } from '@/features/timetable/components/timetable-week';
import { DAY_LABELS, TIMETABLE_DAYS } from '@/features/timetable/timetable.types';
import type { TimetableSlot } from '@/features/timetable/timetable.types';
import type { useRemoteRead } from '@/shared/hooks/use-remote-read';

type ShowClass = (id: number) => void;
interface HomeScheduleProps {
  today: string;
  slots: ReturnType<typeof useRemoteRead<TimetableSlot[]>>;
  scheduled: Pick<ReturnType<typeof useRemoteRead<TaskRead[]>>, 'data' | 'loading' | 'error' | 'refresh'>;
  onClass: ShowClass;
  weekly: boolean;
  onWeekly: (weekly: boolean) => void;
}

export function HomeSchedule({ today, slots, scheduled, onClass, weekly, onWeekly }: HomeScheduleProps) {
  const [picked, setPicked] = useState<string | null>(null);
  const date = picked ?? today;
  const reference = new Date(`${date}T00:00:00+09:00`);
  const dates = weekDates(reference, 0);
  const index = dates.indexOf(date);
  const days = scheduleWeek(dates, slots.data ?? [], scheduled.data ?? []);
  const items = days[index].items;
  const incomplete = scheduled.data?.some(task => !hasScheduleTime(task));
  const ready = slots.data !== null && scheduled.data !== null && !incomplete;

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
      {days.map(({ date: day, items }, i) => <button type="button" key={day}
        aria-current={day === today ? 'date' : undefined} aria-pressed={day === date}
        aria-label={`${taskDateLabel(day)}${ready ? `, 일정 ${items.length}개` : ''}`}
        onClick={() => { setPicked(day === today ? null : day); onWeekly(false); }}>
        {DAY_LABELS[TIMETABLE_DAYS[i]]}<span>{Number(day.slice(8))}</span>
        <i className={items.length ? 'has-items' : undefined} />
      </button>)}
    </div>
    <div className="schedule-heading" aria-live="polite">
      {weekly ? <strong>{dates[0].slice(0, 4)}년 {taskDateLabel(dates[0])} – {taskDateLabel(dates[6])}</strong>
        : <><strong>{date === today && '오늘, '}{taskDateLabel(date)}</strong>{ready && <span>{items.length}개 일정</span>}</>}
    </div>
    {(slots.loading || scheduled.loading) && <p role="status">일정을 불러오고 있어요.</p>}
    {!!slots.error && <p>수업 조회 실패 <button type="button" onClick={slots.refresh}>수업 다시 불러오기</button></p>}
    {!!scheduled.error && <p>확정 일정 조회 실패 <button type="button" onClick={scheduled.refresh}>확정 일정 다시 불러오기</button></p>}
    {incomplete && <p>시간을 확인할 수 없는 일정은 아래 확정된 일정 목록에서 확인해 주세요.</p>}
    {weekly ? <WeekGrid days={days} selected={date} onClass={onClass} /> :
      items.length > 0 ? <ul className="schedule-list">
        {items.map(item => <li key={`${item.kind}-${item.id}`}>
          <ScheduleAction item={item} onClass={onClass} className="schedule-row">
            <span className="schedule-times">{item.start}<small>{item.end}</small></span>
            <i className={`color-${item.color}`} /><strong>{item.title}</strong>
            <span className={`schedule-kind color-${item.color}`}>{item.kind}</span>
          </ScheduleAction>
        </li>)}
      </ul> : ready && <div className="schedule-empty"><AppIcon name="timetable" />이날은 표시할 일정이 없어요.</div>}
    <div className="schedule-note"><TimetableIcon name="info" />등록한 수업과 확정된 일정만 표시해요.</div>
  </section>;
}

function ScheduleAction({ item, onClass, children, className, style }: {
  item: ScheduleItem; onClass: ShowClass; children: ReactNode; className: string; style?: CSSProperties;
}) {
  const label = `${item.kind} ${item.title}, ${item.start}–${item.end}`;
  const props = { className, style, 'aria-label': label, title: label };
  return item.kind === '수업' ? <button type="button" {...props} onClick={() => onClass(item.id)}>{children}</button>
    : <a {...props} href={`/#planner?taskId=${item.id}`}>{children}</a>;
}

function WeekGrid({ days, selected, onClass }: {
  days: ReturnType<typeof scheduleWeek>; selected: string; onClass: ShowClass;
}) {
  const columns = days.map(day => ({ ...day, blocks: weekBlocks(day.items) }));
  const all = columns.flatMap(day => day.blocks);
  const first = Math.min(9, ...all.map(block => Math.floor(block.start / 60)));
  const last = Math.min(24, Math.max(21, ...all.map(block => Math.ceil(block.end / 60))));
  const hours = Array.from({ length: last - first }, (_, i) => first + i);
  return <div className="schedule-grid" role="group" aria-label="주간 일정">
    <div className="schedule-hours" aria-hidden="true">
      {hours.map(hour => <span key={hour}>{String(hour).padStart(2, '0')}</span>)}
    </div>
    {columns.map(({ date, blocks }) => <div key={date} className="schedule-column" role="group"
      aria-label={taskDateLabel(date)} data-selected={date === selected}>
      {blocks.map(({ item, start, end, column, columns }) => <ScheduleAction key={`${item.kind}-${item.id}`}
        className={`schedule-block color-${item.color}`} item={item} onClass={onClass}
        style={{ top: `${(start / 60 - first) / hours.length * 100}%`, height: `${(end - start) / 60 / hours.length * 100}%`,
          left: `${column / columns * 100}%`, width: `${100 / columns}%` }}>
        <strong style={{ WebkitLineClamp: end - start >= 125 ? 3 : end - start >= 100 ? 2 : 1 }}>{item.title}</strong>
        {end - start >= 90 && <small>{item.start}</small>}
      </ScheduleAction>)}
    </div>)}
  </div>;
}

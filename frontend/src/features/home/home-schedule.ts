import { localDateTimeKey } from '@/features/tasks/task-time';
import type { GoogleDay, GoogleEvent } from '@/features/calendar/calendar-week';
import type { TaskRead } from '@/features/tasks/task.types';
import { displayTime, timeMinutes } from '@/features/timetable/api/timetable.api';
import { TIMETABLE_DAYS } from '@/features/timetable/timetable.types';
import type { TimetableSlot } from '@/features/timetable/timetable.types';

type ItemSource = { kind: '수업' | '확정 일정'; id: number } | { kind: 'Google'; id: string };
type ItemDetails = ItemSource & {
  title: string;
  color: string;
  differentTime?: boolean;
  free?: boolean;
};

export type ScheduleItem = ItemDetails & {
  start: string;
  end: string;
};

export type AllDayItem = GoogleDay & { differentTime: boolean };

export function hasScheduleTime(task: TaskRead): task is TaskRead & { scheduledStartAt: string; scheduledEndAt: string } {
  return !!task.scheduledStartAt && !!task.scheduledEndAt
    && localDateTimeKey(task.scheduledStartAt) < localDateTimeKey(task.scheduledEndAt);
}

export function scheduleWeek(dates: string[], slots: TimetableSlot[], scheduled: TaskRead[], google: GoogleEvent[] = []) {
  const days = dates.map((date, index) => {
    const items: ScheduleItem[] = slots.filter(slot => slot.dayOfWeek === TIMETABLE_DAYS[index]).map(slot => ({
      kind: '수업', id: slot.id, title: slot.subjectName, color: slot.color.toLowerCase(),
      start: displayTime(slot.startTime), end: displayTime(slot.endTime),
    }));
    const allDay: AllDayItem[] = [];
    return { date, items, allDay };
  });

  function addTimed(details: ItemDetails, start: string, end: string) {
    const first = start.slice(0, 10);
    const last = end.slice(0, 10);
    for (const { date, items } of days) {
      if (date < first || date > last || (date === last && timeMinutes(end.slice(11)) === 0)) continue;
      items.push({
        ...details,
        start: date === first ? displayTime(start.slice(11)) : '00:00',
        end: date === last ? displayTime(end.slice(11)) : '24:00',
      });
    }
  }

  // 서버가 연결을 확인했고 현재 화면에도 같은 시간의 Task가 있을 때만 Google 항목을 합친다.
  const tasks = new Map(scheduled.filter(hasScheduleTime).map(task => [task.id, task]));
  const differentTimes = new Set<number>();
  for (const event of google) {
    const task = event.linkedTaskId === null ? undefined : tasks.get(event.linkedTaskId);
    if (task && event.kind === 'TIMED'
      && localDateTimeKey(task.scheduledStartAt) === localDateTimeKey(event.startAt)
      && localDateTimeKey(task.scheduledEndAt) === localDateTimeKey(event.endAt)) continue;
    if (task) differentTimes.add(task.id);
    if (event.kind === 'ALL_DAY') {
      for (const day of days) {
        if (day.date >= event.startDate && day.date < event.endDateExclusive) {
          day.allDay.push({ ...event, differentTime: !!task });
        }
      }
    } else {
      addTimed({ kind: 'Google', id: event.key, title: event.title, color: 'google', free: !event.busy,
        differentTime: !!task }, event.startAt, event.endAt);
    }
  }
  for (const task of tasks.values()) {
    addTimed({ kind: '확정 일정', id: task.id, title: task.title, color: 'confirmed', differentTime: differentTimes.has(task.id) },
      task.scheduledStartAt, task.scheduledEndAt);
  }
  for (const { items } of days) items.sort((a, b) => timeMinutes(a.start) - timeMinutes(b.start)
    || (typeof a.id === 'number' && typeof b.id === 'number' ? a.id - b.id : a.kind.localeCompare(b.kind)));
  return days;
}

// 시간이 겹치는 묶음만 폭을 나눠서 배치한다. 짧은 일정도 선택할 수 있게 최소 높이를 반영한다.
export function weekBlocks(items: ScheduleItem[]) {
  const blocks: { item: ScheduleItem; start: number; end: number; column: number; columns: number }[] = [];
  let groupStart = 0;
  let ends: number[] = [];
  function finishGroup() {
    for (let i = groupStart; i < blocks.length; i++) blocks[i].columns = ends.length;
    groupStart = blocks.length;
    ends = [];
  }
  for (const item of items) {
    // 자정 직전에도 최소 표시 높이를 확보한다. 실제 시작·종료 시각은 item에 유지한다.
    const start = Math.min(timeMinutes(item.start), 24 * 60 - 30);
    const end = Math.max(start + 30, timeMinutes(item.end));
    if (ends.every(value => value <= start)) finishGroup();
    const free = ends.findIndex(value => value <= start);
    const column = free === -1 ? ends.length : free;
    ends[column] = end;
    blocks.push({ item, start, end, column, columns: 1 });
  }
  finishGroup();
  return blocks;
}

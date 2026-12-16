import { localDateTimeKey } from '@/features/tasks/task-time';
import type { TaskRead } from '@/features/tasks/task.types';
import { displayTime, timeMinutes } from '@/features/timetable/api/timetable.api';
import { TIMETABLE_DAYS } from '@/features/timetable/timetable.types';
import type { TimetableSlot } from '@/features/timetable/timetable.types';

export interface ScheduleItem {
  kind: '수업' | '확정 일정';
  id: number;
  title: string;
  start: string;
  end: string;
  color: string;
}

export function hasScheduleTime(task: TaskRead): task is TaskRead & { scheduledStartAt: string; scheduledEndAt: string } {
  return !!task.scheduledStartAt && !!task.scheduledEndAt
    && localDateTimeKey(task.scheduledStartAt) < localDateTimeKey(task.scheduledEndAt);
}

// 수업은 요일마다 반복하고, 확정 일정은 실제로 걸치는 날짜에만 표시한다. 자정 종료는 다음 날에 포함하지 않는다.
export function scheduleWeek(dates: string[], slots: TimetableSlot[], scheduled: TaskRead[]) {
  const days = dates.map((date, index) => {
    const items: ScheduleItem[] = slots.filter(slot => slot.dayOfWeek === TIMETABLE_DAYS[index]).map(slot => ({
      kind: '수업', id: slot.id, title: slot.subjectName, color: slot.color.toLowerCase(),
      start: displayTime(slot.startTime), end: displayTime(slot.endTime),
    }));
    return { date, items };
  });
  for (const task of scheduled) {
    if (!hasScheduleTime(task)) continue;
    const { scheduledStartAt: start, scheduledEndAt: end } = task;
    const first = start.slice(0, 10);
    const last = end.slice(0, 10);
    for (const { date, items } of days) {
      if (date < first || date > last || (date === last && timeMinutes(end.slice(11)) === 0)) continue;
      items.push({
        kind: '확정 일정', id: task.id, title: task.title, color: 'confirmed',
        start: date === first ? displayTime(start.slice(11)) : '00:00',
        end: date === last ? displayTime(end.slice(11)) : '24:00',
      });
    }
  }
  for (const { items } of days) items.sort((a, b) => timeMinutes(a.start) - timeMinutes(b.start) || a.id - b.id);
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

import { localDateTimeKey, validLocalDate, validLocalDateTime } from '@/features/tasks/task-time';

interface GoogleItem {
  key: string;
  title: string;
  busy: boolean;
  linkedTaskId: number | null;
}

export type GoogleDay = GoogleItem & { kind: 'ALL_DAY'; startDate: string; endDateExclusive: string };
export type GoogleEvent = GoogleDay | GoogleItem & { kind: 'TIMED'; startAt: string; endAt: string };

// 서버는 시각이 있는 일정을 서울 기준으로 준다. 종일 날짜에는 시간대 변환을 적용하지 않는다.
function seoulTime(value: unknown): string {
  const time = typeof value === 'string' && value.endsWith('+09:00') ? value.slice(0, -6) : null;
  if (!validLocalDateTime(time)) throw new Error('Invalid Calendar time');
  return time;
}

export function readCalendarWeek(body: unknown, monday: string): GoogleEvent[] {
  const week = body as { weekStart?: unknown; items?: unknown } | null;
  if (week?.weekStart !== monday || !Array.isArray(week.items)) throw new Error('Invalid Calendar week');
  const keys = new Set<string>();
  return week.items.map((raw: unknown) => {
    const event = raw as Record<string, unknown> | null;
    if (!event || typeof event.key !== 'string' || !event.key || keys.has(event.key)
      || typeof event.title !== 'string' || !event.title.trim() || typeof event.busy !== 'boolean'
      || (event.linkedTaskId != null && (!Number.isSafeInteger(event.linkedTaskId) || Number(event.linkedTaskId) < 1))) {
      throw new Error('Invalid Calendar event');
    }
    keys.add(event.key);
    const base = { key: event.key, title: event.title, busy: event.busy,
      linkedTaskId: typeof event.linkedTaskId === 'number' ? event.linkedTaskId : null };
    if (event.kind === 'ALL_DAY' && validLocalDate(event.startDate) && validLocalDate(event.endDateExclusive)
      && event.startDate < event.endDateExclusive) {
      return { ...base, kind: 'ALL_DAY', startDate: event.startDate, endDateExclusive: event.endDateExclusive };
    }
    if (event.kind === 'TIMED') {
      const startAt = seoulTime(event.startAt);
      const endAt = seoulTime(event.endAt);
      if (localDateTimeKey(startAt) < localDateTimeKey(endAt)) return { ...base, kind: 'TIMED', startAt, endAt };
    }
    throw new Error('Invalid Calendar interval');
  });
}

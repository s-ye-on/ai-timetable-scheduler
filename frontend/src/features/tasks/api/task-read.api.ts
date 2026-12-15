import { TASK_STATUSES, RECOMMENDATION_STATUSES, TASK_DAY_LABELS } from '@/features/tasks/task.types';
import type { TaskDay, TaskRead, TaskReadClient, RecommendationRead } from '@/features/tasks/task.types';
import { localDateTimeKey, validLocalDate, validLocalDateTime } from '@/features/tasks/task-time';

function isTaskDay(day: unknown): day is TaskDay {
  return typeof day === 'string' && Object.hasOwn(TASK_DAY_LABELS, day);
}

export function parseTask(body: unknown): TaskRead {
  const task = body as (Omit<TaskRead, 'excludedDaysOfWeek' | 'excludedDates'> & { excludedDaysOfWeek?: unknown; excludedDates?: unknown }) | null;
  const excludedDaysOfWeek = task?.excludedDaysOfWeek === undefined ? [] : task.excludedDaysOfWeek;
  const excludedDates = task?.excludedDates === undefined ? [] : task.excludedDates;
  if (!task || typeof task !== 'object' || !Number.isSafeInteger(task.id) || task.id <= 0 || typeof task.title !== 'string' || !task.title.trim()
    || !TASK_STATUSES.includes(task.status) || !Number.isInteger(task.durationMinutes) || task.durationMinutes <= 0
    || !['STUDY', 'ASSIGNMENT', 'APPOINTMENT', 'PERSONAL'].includes(task.category) || !['HIGH', 'NORMAL', 'LOW'].includes(task.priority)
    || ![true, false, null].includes(task.dateRequired) || ![true, false, null].includes(task.timeRequired)
    || [task.preferredDate, task.preferredStartDate, task.preferredEndDate, task.deadline].some((value) => value !== null && !validLocalDate(value))
    || [task.scheduledStartAt, task.scheduledEndAt].some((value) => value !== null && !validLocalDateTime(value))
    || task.description !== null && typeof task.description !== 'string'
    || task.preferredDayOfWeek !== null && !isTaskDay(task.preferredDayOfWeek)
    || !Array.isArray(excludedDaysOfWeek) || !excludedDaysOfWeek.every(isTaskDay)
    || new Set(excludedDaysOfWeek).size !== excludedDaysOfWeek.length
    || !Array.isArray(excludedDates) || !excludedDates.every(validLocalDate) || new Set(excludedDates).size !== excludedDates.length
    || task.preferredTimeRange !== null && !['ANYTIME', 'MORNING', 'LUNCH', 'AFTERNOON', 'EVENING'].includes(task.preferredTimeRange)
    || task.preferredStartTime !== null && !/^(?:[01]\d|2[0-3]):[0-5]\d(?::[0-5]\d(?:\.\d{1,9})?)?$/.test(task.preferredStartTime)) throw new Error('Invalid task response');
  return { ...task, excludedDaysOfWeek, excludedDates };
}
export function parseHistory(body: unknown, taskId: number): RecommendationRead[] {
  if (!Array.isArray(body)) throw new Error('Invalid recommendation history');
  return body.map((item: RecommendationRead) => {
    if (!item || !Number.isSafeInteger(item.id) || item.id <= 0 || item.taskId !== taskId || !RECOMMENDATION_STATUSES.includes(item.status)
      || !validLocalDateTime(item.recommendedStartAt) || !validLocalDateTime(item.recommendedEndAt)
      || localDateTimeKey(item.recommendedStartAt) >= localDateTimeKey(item.recommendedEndAt)
      || !Number.isInteger(item.rank) || item.rank <= 0 || !Number.isInteger(item.score) || typeof item.syncRetryable !== 'boolean'
      || [item.rescheduledStartAt, item.rescheduledEndAt, item.pendingRescheduleStartAt].some((value) => value != null && !validLocalDateTime(value))
      || (item.rescheduledStartAt == null) !== (item.rescheduledEndAt == null)
      || (item.rescheduledStartAt && item.rescheduledEndAt && localDateTimeKey(item.rescheduledStartAt) >= localDateTimeKey(item.rescheduledEndAt))
      || (item.scheduleRevision != null && !/^[0-9a-f-]{36}$/.test(item.scheduleRevision))
      || (item.pendingRescheduleStartAt != null && item.scheduleRevision == null)
      || (item.fitScore != null && (!Number.isFinite(item.fitScore) || item.fitScore < 0 || item.fitScore > 100))
      || item.reason !== null && typeof item.reason !== 'string'
      || ![null, 'EXACT', 'TIME_CHANGED', 'DATE_CHANGED', 'DATE_AND_TIME_CHANGED', 'GENERAL'].includes(item.matchType)) throw new Error('Invalid recommendation history');
    return item;
  });
}
const OUTCOMES = ['CHANGED', 'UNCHANGED', 'PENDING', 'RETRYABLE', 'EXTERNAL_CHANGE'] as const;
export type RescheduleOutcome = typeof OUTCOMES[number];
export type RescheduleScope = 'SAME_DAY' | 'FLEXIBLE_DATE';
export type RescheduleOption = { startAt: string; endAt: string; fitScore: number; reason: string };
type RescheduleOptions = {
  currentStartAt: string;
  currentEndAt: string;
  scheduleRevision: string | null;
  candidates: RescheduleOption[];
};

function parseRescheduleOptions(body: unknown): RescheduleOptions {
  const response = body as RescheduleOptions | null;
  if (!response || !validLocalDateTime(response.currentStartAt) || !validLocalDateTime(response.currentEndAt)
    || localDateTimeKey(response.currentStartAt) >= localDateTimeKey(response.currentEndAt)
    || response.scheduleRevision !== null && !/^[0-9a-f-]{36}$/.test(response.scheduleRevision)
    || !Array.isArray(response.candidates) || response.candidates.length > 3
    || response.candidates.some((item) => !item || !validLocalDateTime(item.startAt) || !validLocalDateTime(item.endAt)
      || localDateTimeKey(item.startAt) >= localDateTimeKey(item.endAt)
      || !Number.isFinite(item.fitScore) || item.fitScore < 0 || item.fitScore > 100 || typeof item.reason !== 'string')) {
    throw new Error('Invalid reschedule options response');
  }
  return response;
}

function parseOutcome(body: unknown): RescheduleOutcome {
  const outcome = (body as { outcome?: RescheduleOutcome } | null)?.outcome;
  if (!outcome || !OUTCOMES.includes(outcome)) throw new Error('Invalid reschedule response');
  return outcome;
}

export class TaskReadApi {
  constructor(private readonly client: TaskReadClient) {}
  async list(): Promise<TaskRead[]> {
    const body = await this.client.authenticatedRequest('/tasks');
    if (!Array.isArray(body)) throw new Error('Invalid tasks response');
    return body.map(parseTask);
  }
  async read(id: number): Promise<TaskRead> {
    const task = parseTask(await this.client.authenticatedRequest(`/tasks/${id}`));
    if (task.id !== id) throw new Error('Task identity mismatch');
    return task;
  }
  async history(id: number): Promise<RecommendationRead[]> {
    return parseHistory(await this.client.authenticatedRequest(`/tasks/${id}/recommendations?includeHistory=true`), id);
  }

  async rescheduleOptions(id: number, scope: RescheduleScope, signal: AbortSignal) {
    return parseRescheduleOptions(await this.client.authenticatedRequest(`/tasks/${id}/reschedule/options?scope=${scope}`, { signal }));
  }

  async reschedule(id: number, startAt: string, expectedRevision: string | null, scope?: RescheduleScope) {
    return parseOutcome(await this.client.authenticatedRequest(`/tasks/${id}/reschedule`, {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ startAt, expectedRevision, scope }),
    }));
  }

  async resolveReschedule(id: number, revision: string, action: 'check' | 'retry' | 'keep') {
    return parseOutcome(await this.client.authenticatedRequest(`/tasks/${id}/reschedule/${revision}/${action}`, { method: 'POST' }));
  }

  async cancelScheduled(id: number): Promise<void> {
    await this.client.authenticatedRequest(`/tasks/${id}/cancel`, { method: 'POST' });
  }
}
export function scheduledTasks(tasks: TaskRead[]): TaskRead[] {
  return tasks.filter((task) => task.status === 'SCHEDULED').sort((a, b) => {
    const start = (task: TaskRead) => task.scheduledStartAt ? localDateTimeKey(task.scheduledStartAt) : '~';
    return start(a).localeCompare(start(b)) || a.id - b.id;
  });
}
export function currentSync(task: TaskRead, history: RecommendationRead[]) {
  if (!task.scheduledStartAt || !task.scheduledEndAt) return null;
  return history.filter((item) => ['SELECTED', 'SYNCED', 'SYNC_FAILED', 'CANCEL_PENDING', 'CANCELED'].includes(item.status)
    && localDateTimeKey(item.rescheduledStartAt ?? item.recommendedStartAt) === localDateTimeKey(task.scheduledStartAt!)
    && localDateTimeKey(item.rescheduledEndAt ?? item.recommendedEndAt) === localDateTimeKey(task.scheduledEndAt!)).sort((a, b) => b.id - a.id)[0] || null;
}

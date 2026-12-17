import type { RecommendationRead, TaskRead, TaskReadClient } from '@/features/tasks/task.types';
import { parseHistory, parseTask } from '@/features/tasks/api/task-read.api';
import { validLocalDate, validLocalDateTime } from '@/features/tasks/task-time';

export interface RecommendationGeneration { message: string; recommendations: RecommendationRead[] }

export type RescheduleTarget = { title: string | null; date: string | null; startTime: string | null };
export type RescheduleChange = { date: string | null; startTime: string | null; relativeMinutes: number | null };
export type RescheduleAnalysis = { target: RescheduleTarget; change: RescheduleChange; ambiguousDate: string | null };
export type RescheduleTargetCandidate = {
  taskId: number; title: string; currentStartAt: string; currentEndAt: string; durationMinutes: number; scheduleRevision: string | null;
};
export type RescheduleTargets = { candidates: RescheduleTargetCandidate[]; total: number; hasPendingChange: boolean };

export type NaturalLanguageSubmission =
  | { kind: 'CREATED'; task: TaskRead }
  | { kind: 'RESCHEDULE'; reschedule: RescheduleAnalysis }
  | { kind: 'CLARIFY' }
  | { kind: 'UNSUPPORTED' };

function validLocalTime(value: unknown): value is string {
  return typeof value === 'string' && /^(?:[01]\d|2[0-3]):[0-5]\d(?::00)?$/.test(value);
}

function normalizeLocalTime(value: string | null): string | null {
  return value === null ? null : value.slice(0, 5);
}

function parseRescheduleAnalysis(value: unknown): RescheduleAnalysis {
  const analysis = value as RescheduleAnalysis | null;
  const target = analysis?.target;
  const change = analysis?.change;
  if (!analysis || !target || !change
    || analysis.ambiguousDate !== null && !validLocalDate(analysis.ambiguousDate)
    || target.title !== null && (typeof target.title !== 'string' || !target.title.trim() || target.title.length > 100)
    || target.date !== null && !validLocalDate(target.date)
    || target.startTime !== null && !validLocalTime(target.startTime)
    || change.date !== null && !validLocalDate(change.date)
    || change.startTime !== null && !validLocalTime(change.startTime)
    || change.relativeMinutes !== null && (!Number.isInteger(change.relativeMinutes) || change.relativeMinutes === 0
      || change.relativeMinutes < -2147483648 || change.relativeMinutes > 2147483647)
    || change.relativeMinutes !== null && (change.date !== null || change.startTime !== null || analysis.ambiguousDate !== null)
    || analysis.ambiguousDate != null && (target.date != null || change.date != null)) {
    throw new Error('Invalid reschedule analysis');
  }
  return {
    target: { ...target, title: target.title?.trim() ?? null, startTime: normalizeLocalTime(target.startTime) },
    change: { ...change, startTime: normalizeLocalTime(change.startTime) },
    ambiguousDate: analysis.ambiguousDate ?? null,
  };
}

function parseRescheduleTargets(value: unknown): RescheduleTargets {
  const response = value as RescheduleTargets | null;
  if (!response || !Array.isArray(response.candidates) || !Number.isSafeInteger(response.total) || response.total < 0
    || response.candidates.length > 5 || response.total < response.candidates.length || typeof response.hasPendingChange !== 'boolean'
    || response.candidates.some((candidate) => !candidate || !Number.isSafeInteger(candidate.taskId) || candidate.taskId <= 0
      || typeof candidate.title !== 'string' || !candidate.title.trim() || candidate.title.length > 100
      || !validLocalDateTime(candidate.currentStartAt) || !validLocalDateTime(candidate.currentEndAt)
      || candidate.currentStartAt >= candidate.currentEndAt || !Number.isInteger(candidate.durationMinutes) || candidate.durationMinutes <= 0
      || candidate.scheduleRevision !== null && (typeof candidate.scheduleRevision !== 'string' || !/^[0-9a-f-]{36}$/.test(candidate.scheduleRevision)))) {
    throw new Error('Invalid reschedule targets response');
  }
  return response;
}

/** 일정 분석·추천 생성과 사용자가 선택한 후보의 최종 등록을 요청한다. */
export class TaskPlanningApi {
  constructor(private readonly client: TaskReadClient) {}
  async submit(message: string, durationOverrideMinutes?: number, requestedOperation?: 'CREATE'): Promise<NaturalLanguageSubmission> {
    if (!message.trim() || message.length > 500) throw new Error('Invalid natural-language input');
    const body = await this.client.authenticatedRequest('/tasks/natural-language/submit', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({
        message,
        ...(durationOverrideMinutes === undefined ? {} : { durationOverrideMinutes }),
        ...(requestedOperation === undefined ? {} : { requestedOperation }),
      }),
    });
    if (!body || typeof body !== 'object' || !('kind' in body) || typeof body.kind !== 'string') throw new Error('Invalid natural-language submission');
    if (body.kind === 'CREATED') {
      if (!('task' in body) || !body.task || typeof body.task !== 'object') throw new Error('Invalid created task');
      // Create 응답에는 확정 시각이 없다. Read와 공통인 조건 계약을 검증한다.
      const task = parseTask({ ...body.task, scheduledStartAt: null, scheduledEndAt: null });
      if (task.status !== 'UNSCHEDULED') throw new Error('Unexpected created task status');
      return { kind: 'CREATED', task };
    }
    if (body.kind === 'RESCHEDULE') {
      if (!('reschedule' in body)) throw new Error('Invalid reschedule submission');
      return { kind: 'RESCHEDULE', reschedule: parseRescheduleAnalysis(body.reschedule) };
    }
    if (body.kind === 'CLARIFY' || body.kind === 'UNSUPPORTED') return { kind: body.kind };
    throw new Error('Invalid natural-language submission kind');
  }
  async findRescheduleTargets(target: RescheduleTarget, page = 0): Promise<RescheduleTargets> {
    if (!Number.isSafeInteger(page) || page < 0 || (!target.title && !target.date)) throw new Error('Invalid reschedule target');
    return parseRescheduleTargets(await this.client.authenticatedRequest('/tasks/reschedule/targets', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ ...target, page }),
    }));
  }
  async generate(id: number): Promise<RecommendationGeneration> {
    const body = await this.client.authenticatedRequest(`/tasks/${id}/recommendations`, { method: 'POST' });
    if (!body || typeof body !== 'object' || !('message' in body) || typeof body.message !== 'string'
      || !('recommendations' in body)) throw new Error('Invalid generation response');
    const recommendations = parseHistory(body.recommendations, id);
    if (recommendations.some((item) => item.status !== 'PROPOSED')
      || new Set(recommendations.map((item) => item.id)).size !== recommendations.length
      || new Set(recommendations.map((item) => item.rank)).size !== recommendations.length) throw new Error('Invalid generated candidates');
    return { message: body.message, recommendations };
  }
  async select(taskId: number, recommendationId: number): Promise<RecommendationRead> {
    const body = await this.client.authenticatedRequest(`/recommendations/${recommendationId}/select`, { method: 'POST' });
    const item = parseHistory([body], taskId)[0];
    if (item.id !== recommendationId || !['SYNCED', 'SYNC_FAILED', 'SELECTED'].includes(item.status)) throw new Error('Invalid selection response');
    return item;
  }
}

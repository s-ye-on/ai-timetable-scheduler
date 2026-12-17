import type { RecommendationRead, TaskRead, TaskReadClient } from '@/features/tasks/task.types';
import { parseHistory, parseTask } from '@/features/tasks/api/task-read.api';

export interface RecommendationGeneration { message: string; recommendations: RecommendationRead[] }

export type NaturalLanguageSubmission =
  | { kind: 'CREATED'; task: TaskRead }
  | { kind: 'RESCHEDULE' }
  | { kind: 'CLARIFY' }
  | { kind: 'UNSUPPORTED' };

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
    if (body.kind === 'RESCHEDULE' || body.kind === 'CLARIFY' || body.kind === 'UNSUPPORTED') return { kind: body.kind };
    throw new Error('Invalid natural-language submission kind');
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

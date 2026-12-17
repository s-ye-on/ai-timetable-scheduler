import { expect, it, vi } from 'vitest';
import { TaskPlanningApi } from '@/features/tasks/api/task-planning.api';
import { fixtureTask, fixtureRecommendation } from '@/test/task-api-fixture';

const reschedule = {
  target: { title: '독서 모임', date: '2026-10-26', startTime: null },
  change: { date: null, startTime: '20:00:00', relativeMinutes: null },
  ambiguousDate: null,
};
import { recommendationFit } from '@/features/tasks/components/recommendation-candidates';

it('생성_응답의_없는_확정시각만_null로_연결하고_저장된_조건을_보존한다', async () => {
  const { scheduledStartAt: _start, scheduledEndAt: _end, ...created } = { ...fixtureTask(4), preferredDate: '2026-10-29', preferredStartTime: '19:10', dateRequired: true, timeRequired: true };
  const request = vi.fn().mockResolvedValue({ kind: 'CREATED', task: created });
  expect(await new TaskPlanningApi({ authenticatedRequest: request }).submit('한 시간 뒤 공부 1시간')).toEqual({ kind: 'CREATED', task: { ...created, scheduledStartAt: null, scheduledEndAt: null } });
  expect(request.mock.calls).toEqual([['/tasks/natural-language/submit', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{"message":"한 시간 뒤 공부 1시간"}' }]]);
});
it.each(['', '   ', '가'.repeat(501)])('잘못된_입력은_서버에_전송하지_않는다_%s', async (message) => {
  const request = vi.fn(); await expect(new TaskPlanningApi({ authenticatedRequest: request }).submit(message)).rejects.toThrow(); expect(request).not.toHaveBeenCalled();
});
it.each([null, {}, { kind: 'CREATED', task: { ...fixtureTask(1), status: 'SCHEDULED' } }, { kind: 'CREATED', task: { ...fixtureTask(1), preferredStartTime: '25:10' } }])('잘못된_분석_응답을_저장_성공으로_표시하지_않는다_%j', async (response) => {
  await expect(new TaskPlanningApi({ authenticatedRequest: vi.fn().mockResolvedValue(response) }).submit('공부 1시간')).rejects.toThrow();
});
it.each(['CLARIFY', 'UNSUPPORTED'] as const)('생성하지_않는_의도_%s를_Task로_바꾸지_않는다', async (kind) => {
  const request = vi.fn().mockResolvedValue({ kind });
  expect(await new TaskPlanningApi({ authenticatedRequest: request }).submit('내일 독서 모임 저녁 8시로 바꿔줘')).toEqual({ kind });
});
it('시간_변경_응답은_새_Task로_바꾸지_않고_초_없는_시각으로_정규화한다', async () => {
  const request = vi.fn().mockResolvedValue({ kind: 'RESCHEDULE', reschedule });
  expect(await new TaskPlanningApi({ authenticatedRequest: request }).submit('내일 독서 모임 저녁 8시로 바꿔줘')).toEqual({
    kind: 'RESCHEDULE', reschedule: { ...reschedule, change: { ...reschedule.change, startTime: '20:00' } },
  });
});
it.each([
  { kind: 'RESCHEDULE' }, { kind: 'RESCHEDULE', reschedule: {} },
  { kind: 'RESCHEDULE', reschedule: { ...reschedule, ambiguousDate: '2026-10-26', target: { ...reschedule.target, date: '2026-10-26' } } },
  { kind: 'RESCHEDULE', reschedule: { ...reschedule, change: { ...reschedule.change, relativeMinutes: 30 } } },
])('잘못된_시간_변경_분석_응답을_거절한다_%j', async (response) => {
  await expect(new TaskPlanningApi({ authenticatedRequest: vi.fn().mockResolvedValue(response) }).submit('독서 모임 바꿔줘')).rejects.toThrow();
});
it('상대_시간_변경은_Java_int_범위의_0이_아닌_값만_날짜_시각_변경과_독립적으로_받는다', async () => {
  const relative = { ...reschedule, change: { date: null, startTime: null, relativeMinutes: -2880 } };
  await expect(new TaskPlanningApi({ authenticatedRequest: vi.fn().mockResolvedValue({ kind: 'RESCHEDULE', reschedule: relative }) }).submit('이틀 앞당겨줘'))
    .resolves.toEqual({ kind: 'RESCHEDULE', reschedule: relative });
  const withDate = { ...relative, change: { ...relative.change, date: '2026-10-26' } };
  await expect(new TaskPlanningApi({ authenticatedRequest: vi.fn().mockResolvedValue({ kind: 'RESCHEDULE', reschedule: withDate }) }).submit('이틀 앞당겨줘')).rejects.toThrow();
});
it('변경_대상은_분석_결과만_보내_별도_조회하고_현재_시간과_소요시간을_보존한다', async () => {
  const response = { candidates: [{ taskId: 3, title: '독서 모임', currentStartAt: '2026-10-26T19:00:00', currentEndAt: '2026-10-26T21:00:00', durationMinutes: 120, scheduleRevision: '12ccabb2-bbf9-4f8f-8f91-5ef54ef677ca' }], total: 1, hasPendingChange: false };
  const request = vi.fn().mockResolvedValue(response); const api = new TaskPlanningApi({ authenticatedRequest: request });
  expect(await api.findRescheduleTargets(reschedule.target)).toEqual(response);
  expect(request.mock.calls).toEqual([['/tasks/reschedule/targets', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{"title":"독서 모임","date":"2026-10-26","startTime":null,"page":0}' }]]);
});
it.each([
  { candidates: [], total: 0, hasPendingChange: false },
  { candidates: [{ taskId: 3, title: '독서 모임', currentStartAt: '2026-10-26T19:00:00', currentEndAt: '2026-10-26T21:00:00', durationMinutes: 120, scheduleRevision: null }], total: 1, hasPendingChange: true },
])('변경_대상_조회_계약을_검증한다_%j', async (body) => {
  await expect(new TaskPlanningApi({ authenticatedRequest: vi.fn().mockResolvedValue(body) }).findRescheduleTargets(reschedule.target)).resolves.toEqual(body);
});
it('빈_추천과_메시지는_정상_계약이고_점수나_서버_순위를_변경하지_않는다', async () => {
  const items = [{ ...fixtureRecommendation(1), rank: 2, score: 139 }, { ...fixtureRecommendation(1, 'PROPOSED', 12), rank: 1, score: 70 }];
  const request = vi.fn().mockResolvedValueOnce({ message: '추천 없음', recommendations: [] }).mockResolvedValueOnce({ message: '안내', recommendations: items });
  const api = new TaskPlanningApi({ authenticatedRequest: request });
  expect(await api.generate(1)).toEqual({ message: '추천 없음', recommendations: [] });
  expect((await api.generate(1)).recommendations).toEqual(items);
  expect(request.mock.calls.every(([path, options]) => path === '/tasks/1/recommendations' && options.method === 'POST')).toBe(true);
});
it.each([
  {}, [], { message: null, recommendations: [] }, { message: '안내', recommendations: [fixtureRecommendation(2)] },
  { message: '안내', recommendations: [fixtureRecommendation(1, 'SYNCED')] },
  { message: '안내', recommendations: [fixtureRecommendation(1), fixtureRecommendation(1)] },
  { message: '안내', recommendations: [fixtureRecommendation(1), fixtureRecommendation(1, 'PROPOSED', 12)] },
])('다른_Task_잘못된_상태_중복_순위_등의_생성_응답을_거절한다_%j', async (body) => {
  await expect(new TaskPlanningApi({ authenticatedRequest: vi.fn().mockResolvedValue(body) }).generate(1)).rejects.toThrow();
});
it('표시만_140점_기준으로_소수점_한자리_환산한다', () => {
  expect([0, 70, 87, 130, 140].map(recommendationFit)).toEqual([0, 50, 62.1, 92.9, 100]);
});

it.each([-0.1, 100.1, NaN, '91.4'])('잘못된_추천_적합도_%s를_응답에서_거절한다', async (fitScore) => {
  const recommendations = [{ ...fixtureRecommendation(1), fitScore }];
  const request = vi.fn().mockResolvedValue({ message: '안내', recommendations });
  await expect(new TaskPlanningApi({ authenticatedRequest: request }).generate(1)).rejects.toThrow();
});

it.each(['SYNCED', 'SYNC_FAILED', 'SELECTED'] as const)('등록_%s_응답을_성공으로_뭉개지_않고_서버_상태대로_반환한다', async (status) => {
  const item = fixtureRecommendation(1, status);
  const request = vi.fn().mockResolvedValue(item);
  expect(await new TaskPlanningApi({ authenticatedRequest: request }).select(1, 10)).toEqual(item);
  expect(request.mock.calls).toEqual([['/recommendations/10/select', { method: 'POST' }]]);
});
it.each([null, {}, fixtureRecommendation(2, 'SYNCED'), fixtureRecommendation(1, 'PROPOSED'), fixtureRecommendation(1, 'SYNCED', 11)])('잘못된_등록_응답의_후보_Task_상태를_거절한다_%j', async (body) => {
  await expect(new TaskPlanningApi({ authenticatedRequest: vi.fn().mockResolvedValue(body) }).select(1,10)).rejects.toThrow();
});

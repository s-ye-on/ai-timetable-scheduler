import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, expect, it, vi } from 'vitest';
import { AppRoutes } from '@/app/components/app-routes';
import { AuthClient } from '@/features/auth/api/auth-client';
import { AUTH_STORAGE_KEYS } from '@/features/auth/auth.constants';
import { createTaskFixture, fixtureTask, fixtureRecommendation } from '@/test/task-api-fixture';
import { fixtureJson } from '@/test/settings-api-fixture';
import { navigateApp } from '@/app/app-routing';

const scrollIntoView = vi.fn();
const rescheduleResponse = {
  kind: 'RESCHEDULE',
  reschedule: {
    target: { title: '독서 모임', date: '2026-10-26', startTime: null },
    change: { date: null, startTime: '20:00', relativeMinutes: null },
    ambiguousDate: null,
  },
};
const rescheduleTarget = {
  taskId: 31, title: '독서 모임', currentStartAt: '2026-10-26T19:00:00', currentEndAt: '2026-10-26T21:00:00',
  durationMinutes: 120, scheduleRevision: '12ccabb2-bbf9-4f8f-8f91-5ef54ef677ca',
};

beforeEach(() => {
  vi.spyOn(Date, 'now').mockReturnValue(new Date('2026-10-25T00:00:00+09:00').getTime());
  localStorage.clear(); localStorage.setItem(AUTH_STORAGE_KEYS.accessToken, 'fixture-access');
  window.history.replaceState(null, '', '/#planner'); vi.spyOn(window, 'scrollTo').mockImplementation(() => {});
  scrollIntoView.mockClear();
  Object.defineProperty(HTMLElement.prototype, 'scrollIntoView', { configurable: true, value: scrollIntoView });
});

it('비어있거나_500자를_초과하는_입력은_분석하지_않는다', async () => {
  const fixture = mount(); const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: '추천 시간 찾기' }));
  expect(screen.getByRole('alert')).toHaveTextContent('분석할 일정 내용을 입력해 주세요.');
  await user.type(screen.getByLabelText('어떤 일정을 계획하고 있나요?'), '가'.repeat(501));
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(screen.getByRole('alert')).toHaveTextContent('500자 이내로 입력해 주세요.');
  expect(fixture.transport.mock.calls.some(([, options]) => options?.method === 'POST')).toBe(false);
});

it.each([
  [null, undefined], ['1시간', 60], ['2시간', 120], ['3시간', 180], ['직접 선택', 90],
] as const)('소요_시간_%s의_선택_여부를_원문과_분리해_전송한다', async (choice, minutes) => {
  const fixture = mount(); const user = userEvent.setup();
  const message = '공부 2시간';
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), message);
  expect(screen.getByRole('button', { name: '1시간', pressed: true })).toBeVisible();
  expect(screen.getByText(/시간을 정하지 않으면 기본 1시간이에요/)).toBeVisible();
  if (choice !== null) {
    await user.click(screen.getByRole('button', { name: choice }));
    expect(screen.getByRole('button', { name: choice, pressed: true })).toBeVisible();
    if (choice === '직접 선택') {
      expect(screen.getByRole('combobox', { name: '시간' })).toHaveValue('1');
      await user.selectOptions(screen.getByRole('combobox', { name: '분' }), '30');
    }
  }
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  await screen.findByRole('region', { name: '알고리즘 공부' });
  const posts = fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit');
  expect(posts).toHaveLength(1);
  expect(JSON.parse(String(posts[0][1]?.body))).toStrictEqual(choice === null ? { message } : { message, durationOverrideMinutes: minutes });
  await user.click(screen.getByRole('link', { name: /새 일정 입력하기/ }));
  expect(screen.getByText(/시간을 정하지 않으면 기본 1시간이에요/)).toBeVisible();
});

it('직접_선택한_영_시간_영_분은_차단하고_삼십_분으로_고치면_전송한다', async () => {
  const fixture = mount(); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '공부');
  expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
  await user.click(screen.getByRole('button', { name: '직접 선택' }));
  const hours = screen.getByRole('combobox', { name: '시간' });
  const minutes = screen.getByRole('combobox', { name: '분' });
  const submit = screen.getByRole('button', { name: '추천 시간 찾기' });
  expect(within(minutes).getAllByRole('option').map((option) => option.textContent)).toEqual(['0분', '30분']);
  await user.selectOptions(hours, '0');
  await user.click(submit);
  expect(screen.getByRole('alert')).toHaveTextContent('소요 시간을 30분 이상으로 골라 주세요.');
  expect(hours).toHaveAttribute('aria-invalid', 'true');
  expect(minutes).toHaveAttribute('aria-invalid', 'true');
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(0);
  await user.selectOptions(minutes, '30');
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  await user.click(submit);
  expect(await screen.findByRole('region', { name: '알고리즘 공부' })).toBeVisible();
  const posts = fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit');
  expect(posts).toHaveLength(1);
  expect(JSON.parse(String(posts[0][1]?.body))).toStrictEqual({ message: '공부', durationOverrideMinutes: 30 });
});

it.each([
  ['MISSING_LLM_TITLE', 400, '어떤 일정을 계획하고 계신가요? 일정 이름을 포함하여 알려주세요.'],
  ['MISSING_LLM_CATEGORY', 400, '일정 내용을 분류하지 못했어요. 영화 감상·운동·독서도 요청할 수 있어요. 내용을 조금 더 구체적으로 적어 주세요.'],
  ['LLM_CLARIFICATION_REQUIRED', 400, '계획할 활동이나 날짜·시간 조건을 확인해 주세요. 원하는 활동, 오전·오후와 꼭 지켜야 할 조건을 명확하게 입력해 주세요.'],
  ['UNSUPPORTED_LLM_START_SECONDS', 400, '초 단위 시작 시간은 지원하지 않아요.'],
  ['UNSUPPORTED_LLM_RELATIVE_START_RANGE', 400, '최소 시작 시각 조건은 지원하지 않아요.'],
  ['OPENAI_API_FAILED', 502, 'AI 분석 서비스에 연결하지 못했어요'],
] as const)('분석_오류_%s는_안전하게_안내하고_이전_Task로_진행하지_않는다', async (code, status, text) => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit' ? Promise.resolve(fixtureJson({ code, message: '민감한 원문은 표시 금지' }, status)) : original(path, options));
  mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '모호한 요청');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByRole('alert')).toHaveTextContent(text);
  expect(screen.queryByText('민감한 원문은 표시 금지')).not.toBeInTheDocument();
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST').map(([path]) => path)).toEqual(['/tasks/natural-language/submit']);
  expect(window.location.hash).toBe('#planner');
});

it('시간_변경_의도는_새_Task를_저장하거나_자동_추천하지_않고_대상_선택을_보인다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson(rescheduleResponse))
    : path === '/tasks/reschedule/targets' ? Promise.resolve(fixtureJson({ candidates: [rescheduleTarget], total: 1, hasPendingChange: false }))
      : original(path, options));
  mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '내일 독서 모임 저녁 8시로 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByRole('heading', { name: '변경할 일정을 선택해 주세요' })).toBeVisible();
  expect(screen.getByText('10월 26일 (월) 오후 7:00 ~ 오후 9:00 · 120분')).toBeVisible();
  expect(screen.queryByRole('radio')).not.toBeInTheDocument();
  await user.click(screen.getByRole('button', { name: '변경 내용 확인' }));
  expect(await screen.findByRole('dialog')).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST').map(([path]) => path))
    .toEqual(['/tasks/natural-language/submit', '/tasks/reschedule/targets']);
  expect(screen.queryByRole('region', { name: '알고리즘 공부' })).not.toBeInTheDocument();
});

it.each([
  {
    name: '정오를_지나는_변경_후보의_시작과_종료를_표시한다',
    currentStartAt: '2026-10-26T11:30:00',
    currentEndAt: '2026-10-26T12:30:00',
    expected: '10월 26일 (월) 오전 11:30 ~ 오후 12:30 · 60분',
  },
  {
    name: '자정을_지나는_변경_후보의_시작과_종료를_표시한다',
    currentStartAt: '2026-10-26T23:30:00',
    currentEndAt: '2026-10-27T00:30:00',
    expected: '10월 26일 (월) 오후 11:30 ~ 10월 27일 (화) 오전 12:30 · 60분',
  },
])('$name', async ({ currentStartAt, currentEndAt, expected }) => {
  const fixture = planningFixture();
  const original = fixture.transport.getMockImplementation()!;
  const candidate = { ...rescheduleTarget, currentStartAt, currentEndAt, durationMinutes: 60 };
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson(rescheduleResponse))
    : path === '/tasks/reschedule/targets' ? Promise.resolve(fixtureJson({ candidates: [candidate], total: 1, hasPendingChange: false }))
      : original(path, options));
  mount(fixture);
  const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '독서 모임 저녁 8시로 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));

  expect(await screen.findByText(expected)).toBeVisible();
});

it('홈의_검색_결과가_없으면_확정된_일정_목록으로_이동하고_포커스를_옮긴다', async () => {
  const task = fixtureTask(1, 'SCHEDULED');
  const fixture = createTaskFixture([task]); const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson(rescheduleResponse))
    : path === '/tasks/reschedule/targets' ? Promise.resolve(fixtureJson({ candidates: [], total: 0, hasPendingChange: false }))
      : original(path, options));
  window.history.replaceState(null, '', '/#home'); mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '일정을 옮겨줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  await user.click(await screen.findByRole('button', { name: '확정된 일정 보기' }));
  expect(document.activeElement).toBe(document.getElementById('scheduled-title'));
  expect(scrollIntoView).toHaveBeenCalled();
});

it('날짜의_역할은_사용자가_선택하고_분석을_다시_요청하지_않는다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  const ambiguous = { ...rescheduleResponse, reschedule: {
    ...rescheduleResponse.reschedule,
    target: { ...rescheduleResponse.reschedule.target, date: null },
    ambiguousDate: '2026-10-26',
  } };
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson(ambiguous))
    : path === '/tasks/reschedule/targets' ? Promise.resolve(fixtureJson({ candidates: [rescheduleTarget], total: 1, hasPendingChange: false }))
      : original(path, options));
  mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '내일 독서 모임 저녁 8시로 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByText(/은 어떤 날짜인가요/)).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/reschedule/targets')).toHaveLength(0);
  await user.click(screen.getByRole('button', { name: '그날 예정된 독서 모임을 변경할래요' }));
  await screen.findByRole('heading', { name: '변경할 일정을 선택해 주세요' });
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit')).toHaveLength(1);
  const lookup = fixture.transport.mock.calls.find(([path]) => path === '/tasks/reschedule/targets');
  expect(JSON.parse(String(lookup?.[1]?.body))).toEqual({ title: '독서 모임', date: '2026-10-26', startTime: null, page: 0 });
});

it('모호한_날짜를_새_시간으로_고르면_대상_조회에는_넣지_않고_변경_내용에_표시한다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  const ambiguous = { ...rescheduleResponse, reschedule: {
    ...rescheduleResponse.reschedule,
    target: { ...rescheduleResponse.reschedule.target, date: null },
    ambiguousDate: '2026-10-26',
  } };
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson(ambiguous))
    : path === '/tasks/reschedule/targets' ? Promise.resolve(fixtureJson({ candidates: [rescheduleTarget], total: 1, hasPendingChange: false }))
      : original(path, options));
  mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '독서 모임을 내일 저녁 8시로 옮겨줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  await user.click(await screen.findByRole('button', { name: '독서 모임을 그날로 옮길래요' }));
  await screen.findByRole('heading', { name: '변경할 일정을 선택해 주세요' });
  const lookup = fixture.transport.mock.calls.find(([path]) => path === '/tasks/reschedule/targets');
  expect(JSON.parse(String(lookup?.[1]?.body))).toEqual({ title: '독서 모임', date: null, startTime: null, page: 0 });
  expect(screen.getByText(/요청하신 변경 내용은 10월 26일/)).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit')).toHaveLength(1);
});

it('동명_일정은_명시적으로_선택하고_선택만으로_시간_변경_API를_호출하지_않는다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  const later = { ...rescheduleTarget, taskId: 32, currentStartAt: '2026-10-27T14:00:00', currentEndAt: '2026-10-27T15:00:00', durationMinutes: 60 };
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson(rescheduleResponse))
    : path === '/tasks/reschedule/targets' ? Promise.resolve(fixtureJson({ candidates: [rescheduleTarget, later], total: 2, hasPendingChange: false }))
      : original(path, options));
  mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '독서 모임 저녁 8시로 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  await screen.findByRole('heading', { name: '변경할 일정을 선택해 주세요' });
  const radios = screen.getAllByRole('radio', { name: /독서 모임/ });
  expect(radios).toHaveLength(2); expect(radios.every((radio) => !radio.hasAttribute('checked'))).toBe(true);
  expect(within(radios[0].closest('label')!).getByText('10월 26일 (월) 오후 7:00 ~ 오후 9:00 · 120분')).toBeVisible();
  expect(within(radios[1].closest('label')!).getByText('10월 27일 (화) 오후 2:00 ~ 오후 3:00 · 60분')).toBeVisible();
  await user.click(radios[1]);
  expect(radios[1]).toBeChecked();
  await user.click(screen.getByRole('button', { name: '변경 내용 확인' }));
  expect(await screen.findByRole('dialog')).toBeVisible();
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: '닫기' }));
  await user.click(radios[0]);
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(fixture.transport.mock.calls.filter(([path]) => String(path).includes('/reschedule') && path !== '/tasks/reschedule/targets')).toHaveLength(0);
});

it('대상_검색_실패는_분석을_되풀이하지_않고_검색만_다시_시도한다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  let lookupAttempts = 0;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson(rescheduleResponse))
    : path === '/tasks/reschedule/targets' ? ++lookupAttempts === 1 ? Promise.reject(new TypeError('network')) : Promise.resolve(fixtureJson({ candidates: [rescheduleTarget], total: 1, hasPendingChange: false }))
      : original(path, options));
  mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '독서 모임 저녁 8시로 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  await user.click(await screen.findByRole('button', { name: '일정 다시 찾기' }));
  await screen.findByRole('heading', { name: '변경할 일정을 선택해 주세요' });
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit')).toHaveLength(1);
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/reschedule/targets')).toHaveLength(2);
});

it('변경_대상이_여러_페이지면_분석을_반복하지_않고_다음_목록만_조회한다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  const firstPage = Array.from({ length: 5 }, (_, index) => ({ ...rescheduleTarget, taskId: 41 + index, title: `독서 모임 ${index + 1}` }));
  const lastPage = { ...rescheduleTarget, taskId: 46, title: '독서 모임 6' };
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson(rescheduleResponse))
    : path === '/tasks/reschedule/targets'
      ? Promise.resolve(fixtureJson(JSON.parse(String(options?.body)).page === 0
        ? { candidates: firstPage, total: 6, hasPendingChange: false }
        : { candidates: [lastPage], total: 6, hasPendingChange: false }))
      : original(path, options));
  mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '독서 모임 시간을 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  await screen.findByText('독서 모임 1');
  await user.click(screen.getByRole('button', { name: '다음 일정 더 보기' }));
  expect(await screen.findByText('독서 모임 6')).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit')).toHaveLength(1);
  const lookups = fixture.transport.mock.calls.filter(([path]) => path === '/tasks/reschedule/targets');
  expect(lookups).toHaveLength(2);
  expect(JSON.parse(String(lookups[1][1]?.body))).toMatchObject({ page: 1 });
});

it('확인_중인_변경이_있어도_찾은_대상은_선택할_수_있다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson(rescheduleResponse))
    : path === '/tasks/reschedule/targets' ? Promise.resolve(fixtureJson({ candidates: [rescheduleTarget], total: 1, hasPendingChange: true }))
      : original(path, options));
  mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '독서 모임 시간을 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByText('확인 중인 일정 변경이나 취소가 있어요. 아래 일정은 별도로 선택할 수 있어요.')).toBeVisible();
  expect(screen.getByText('독서 모임')).toBeVisible();
  await user.click(screen.getByRole('button', { name: '변경 내용 확인' }));
  expect(await screen.findByRole('dialog')).toBeVisible();
});

it('이전_대상_조회가_늦게_끝나도_수정한_문장의_새_대상을_덮어쓰지_않는다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  let releaseOldLookup!: (value: Response) => void;
  const newResponse = { ...rescheduleResponse, reschedule: { ...rescheduleResponse.reschedule, target: { title: '영어 모임', date: '2026-10-27', startTime: null } } };
  const newTarget = { ...rescheduleTarget, taskId: 88, title: '영어 모임', currentStartAt: '2026-10-27T19:00:00', currentEndAt: '2026-10-27T20:00:00', durationMinutes: 60 };
  fixture.transport.mockImplementation((path, options) => {
    if (path === '/tasks/natural-language/submit') return Promise.resolve(fixtureJson(String(options?.body).includes('영어 모임') ? newResponse : rescheduleResponse));
    if (path === '/tasks/reschedule/targets') return JSON.parse(String(options?.body)).title === '독서 모임'
      ? new Promise((resolve) => { releaseOldLookup = resolve; })
      : Promise.resolve(fixtureJson({ candidates: [newTarget], total: 1, hasPendingChange: false }));
    return original(path, options);
  });
  mount(fixture); const user = userEvent.setup(); const input = await screen.findByLabelText('어떤 일정을 계획하고 있나요?');
  await user.type(input, '독서 모임 시간을 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  await waitFor(() => expect(releaseOldLookup).toBeTypeOf('function'));
  await user.clear(input); await user.type(input, '영어 모임 시간을 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByText('영어 모임')).toBeVisible();
  await act(async () => releaseOldLookup(fixtureJson({ candidates: [rescheduleTarget], total: 1, hasPendingChange: false })));
  expect(screen.getByText('영어 모임')).toBeVisible();
  expect(screen.queryByText('독서 모임')).not.toBeInTheDocument();
});

it('모호한_의도는_사용자_선택에_따라_한_번만_새_일정으로_재제출하고_다시_모호하면_편집을_안내한다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson({ kind: 'CLARIFY' })) : original(path, options));
  mount(fixture); const user = userEvent.setup();
  const input = await screen.findByLabelText('어떤 일정을 계획하고 있나요?');
  await user.type(input, '내일 저녁 8시로 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByText('어떤 작업을 원하시나요?')).toBeVisible();
  await user.click(screen.getByRole('button', { name: '새 일정으로 추천받기' }));
  expect(await screen.findByText('새 일정 내용을 조금 더 알려주세요')).toBeVisible();
  const submissions = fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit');
  expect(submissions).toHaveLength(2);
  expect(JSON.parse(String(submissions[1][1]?.body))).toEqual({ message: '내일 저녁 8시로 바꿔줘', requestedOperation: 'CREATE' });
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(screen.getByRole('alert')).toHaveTextContent('내용을 보완한 뒤 다시 요청해 주세요.');
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit')).toHaveLength(2);
  await user.click(screen.getByRole('button', { name: '입력 다시 보기' }));
  expect(document.activeElement).toBe(input);
  await user.type(input, '새 독서 모임 일정');
  expect(screen.queryByText('새 일정 내용을 조금 더 알려주세요')).not.toBeInTheDocument();
});

it('지원하지_않는_요청은_저장하지_않고_입력_수정을_안내한다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson({ kind: 'UNSUPPORTED' })) : original(path, options));
  mount(fixture); const user = userEvent.setup();
  const input = await screen.findByLabelText('어떤 일정을 계획하고 있나요?');
  await user.type(input, '매주 반복 일정으로 만들어줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByText('이 요청은 아직 지원하지 않아요')).toBeVisible();
  expect(screen.queryByRole('region', { name: '알고리즘 공부' })).not.toBeInTheDocument();
  await user.click(screen.getByRole('button', { name: '문장 수정하기' }));
  expect(document.activeElement).toBe(input);
});

it.each([
  ['REQUIRED_DATE_EXCLUDED', '분석한 필수 날짜나 요일이 제외 조건과 겹쳐요.'],
  ['AM_PM_REQUIRED', '요청하신 시각이 오전인지 오후인지 알려주세요.'],
  ['SCOPED_WEEKDAY_EXCLUSION_UNSUPPORTED', '그 범위의 날짜 제외는 아직 지원하지 않아요.'],
  ['UNKNOWN_REASON', '계획할 활동이나 날짜·시간 조건을 확인해 주세요.'],
  ['constructor', '계획할 활동이나 날짜·시간 조건을 확인해 주세요.'],
  [42, '계획할 활동이나 날짜·시간 조건을 확인해 주세요.'],
] as const)('확인_사유_%s를_안내하고_입력을_보존하며_재요청하지_않는다', async (reasonCode, message) => {
  const fixture = planningFixture();
  const original = fixture.transport.getMockImplementation()!;
  const path = '/tasks/natural-language/submit';
  fixture.transport.mockImplementation((url, options) => url === path
    ? Promise.resolve(fixtureJson({ code: 'LLM_CLARIFICATION_REQUIRED', reasonCode, message: '표시하면 안 되는 모델 문구' }, 400))
    : original(url, options));

  mount(fixture);
  const user = userEvent.setup();
  const input = await screen.findByLabelText('어떤 일정을 계획하고 있나요?');
  await user.type(input, '수정할 일정 요청');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));

  const alert = await screen.findByRole('alert');
  expect(alert).toHaveTextContent(message);
  expect(alert).not.toHaveTextContent('표시하면 안 되는 모델 문구');
  expect(input).toHaveValue('수정할 일정 요청');
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST').map(([url]) => url)).toEqual([path]);
});

it('이전_Task에서_새_분석으로_이동한_뒤_실패하면_이전_조건과_후보를_남기지_않는다', async () => {
  const fixture = createTaskFixture([fixtureTask(1)], { 1: [fixtureRecommendation(1)] });
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit' ? Promise.resolve(fixtureJson({ code: 'LLM_CLARIFICATION_REQUIRED' }, 400)) : original(path, options));
  window.history.replaceState(null, '', '/#planner?taskId=1'); mount(fixture);
  await screen.findByText('저장된 추천 근거');
  await userEvent.click(screen.getByRole('link', { name: /새 일정 입력하기/ }));
  await userEvent.type(screen.getByLabelText('어떤 일정을 계획하고 있나요?'), '다른 요청');
  await userEvent.click(screen.getByRole('button', { name: '추천 시간 찾기' })); await screen.findByRole('alert');
  expect(screen.queryByRole('region', { name: '할 일 1' })).not.toBeInTheDocument();
  expect(screen.queryByText('저장된 추천 근거')).not.toBeInTheDocument();
});

it.each(['문장', '소요 시간'])('분석_중복_클릭과_%s_변경_후_지연된_응답의_화면_이동을_차단한다', async (field) => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  let release!: (response: Response) => void;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit' ? new Promise((resolve) => { release = resolve; }) : original(path, options));
  mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '공부 1시간');
  await user.dblClick(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(screen.getByRole('button', { name: /일정을 분석하고 있어요/ })).toBeDisabled();
  if (field === '소요 시간') {
    await user.click(screen.getByRole('button', { name: '3시간' }));
  } else {
    await user.clear(screen.getByLabelText('어떤 일정을 계획하고 있나요?'));
    await user.type(screen.getByLabelText('어떤 일정을 계획하고 있나요?'), '다른 공부 2시간');
  }
  await act(async () => release(fixtureJson({ kind: 'CREATED', task: fixtureTask(7) }, 201)));
  expect(window.location.hash).toBe('#planner'); expect(screen.queryByRole('region', { name: '할 일 7' })).not.toBeInTheDocument();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit')).toHaveLength(1);
});

it('분석_통신_실패는_자동_재전송하지_않고_먼저_저장_목록_확인을_안내한다', async () => {
  const fixture = planningFixture(); const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit' ? Promise.reject(new TypeError('network secret must not appear')) : original(path, options));
  mount(fixture); const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '공부 1시간');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('자동으로 다시 저장하지 않았어요');
  expect(screen.getByRole('link', { name: '저장한 할 일 확인하기' })).toBeVisible();
  expect(screen.queryByText(/network secret/)).not.toBeInTheDocument();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit')).toHaveLength(1);
});

it('홈에서_한_번_제출하면_추천까지_이어지고_이전_페이지나_저장된_일정을_열어도_재추천하지_않는다', async () => {
  window.history.replaceState(null, '', '/#home'); const fixture = mount();
  await userEvent.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '공부 1시간');
  await userEvent.dblClick(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByText('서버에서 확인한 추천 안내')).toBeVisible();
  await screen.findByRole('heading', { name: '저장된 추천 후보' });
  const posts = () => fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST').map(([path]) => path);
  expect(posts()).toEqual(['/tasks/natural-language/submit', '/tasks/7/recommendations']);

  await act(async () => window.history.back());
  await screen.findByRole('heading', { name: '학생님, 오늘도 나답게.' });
  await act(async () => window.history.forward());
  await screen.findByRole('heading', { name: '저장된 추천 후보' });
  expect(posts()).toHaveLength(2);

  fixture.unmount();
  mount(fixture);
  await screen.findByRole('heading', { name: '저장된 추천 후보' });
  expect(posts()).toHaveLength(2);
  await userEvent.click(screen.getByRole('link', { name: /새 일정 입력하기/ }));
  await userEvent.click(await screen.findByRole('link', { name: /알고리즘 공부/ }));
  expect(await screen.findByRole('heading', { name: '저장된 추천 후보' })).toBeVisible();
  expect(posts()).toHaveLength(2);
});

it.each(['새로고침', '화면_이동과_목록_복원'] as const)('추천_실행_전에_%s하면_추천_이력이_없어도_자동_실행하지_않는다', async (transition) => {
  const fixture = planningFixture();
  const original = fixture.transport.getMockImplementation()!;
  let releaseHistory: ((response: Response) => void) | undefined;
  fixture.transport.mockImplementation((path, options) => {
    if (path === '/tasks/7/recommendations?includeHistory=true' && !releaseHistory) {
      return new Promise((resolve) => { releaseHistory = resolve; });
    }
    return original(path, options);
  });
  const view = mount(fixture);
  const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '공부 1시간');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  await screen.findByRole('region', { name: '알고리즘 공부' });
  await waitFor(() => expect(releaseHistory).toBeDefined());

  if (transition === '새로고침') {
    view.unmount();
    mount(fixture);
  } else {
    await act(async () => navigateApp('/#planner'));
    await user.click(await screen.findByRole('link', { name: /알고리즘 공부/ }));
  }

  await screen.findByText('저장된 추천 이력이 없어요');
  await act(async () => releaseHistory!(fixtureJson([])));
  expect(screen.getByRole('button', { name: '추천 시간 찾기' })).toBeEnabled();
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST').map(([path]) => path))
    .toEqual(['/tasks/natural-language/submit']);
});

it('새_일정의_추천이_실패하면_저장한_조건을_유지하고_추천만_다시_요청한다', async () => {
  const fixture = planningFixture();
  const original = fixture.transport.getMockImplementation()!;
  let failed = false;
  fixture.transport.mockImplementation((path, options) => {
    if (path === '/tasks/7/recommendations' && !failed) {
      failed = true;
      return Promise.resolve(fixtureJson({ code: 'GOOGLE_CALENDAR_FREE_BUSY_FAILED' }, 502));
    }
    return original(path, options);
  });
  mount(fixture);
  const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '공부 1시간');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('할 일은 저장되어 있어요.');
  expect(screen.getByRole('region', { name: '알고리즘 공부' })).toBeVisible();
  await user.click(screen.getByRole('button', { name: '다시 추천받기' }));
  expect(await screen.findByText('서버에서 확인한 추천 안내')).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST').map(([path]) => path))
    .toEqual(['/tasks/natural-language/submit', '/tasks/7/recommendations', '/tasks/7/recommendations']);
});

it('자동_추천_응답이_유실되면_상태를_조회해_이미_저장된_후보를_복원한다', async () => {
  const fixture = planningFixture();
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation(async (path, options) => {
    if (path === '/tasks/7/recommendations') {
      await original(path, options);
      throw new TypeError('lost generation response');
    }
    return original(path, options);
  });
  mount(fixture);
  const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '공부 1시간');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('자동으로 다시 추천하지 않았어요');
  expect(screen.getByRole('button', { name: '추천 시간 찾기' })).toBeDisabled();
  await user.click(screen.getByRole('button', { name: '저장된 작업 상태 확인하기' }));
  expect(await screen.findByRole('heading', { name: '저장된 추천 후보' })).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST').map(([path]) => path))
    .toEqual(['/tasks/natural-language/submit', '/tasks/7/recommendations']);
});

it('상세_재조회에서_접근이_거부되면_기존_카드를_숨기고_등록을_막는다', async () => {
  const fixture = createTaskFixture([fixtureTask(1)], { 1: [fixtureRecommendation(1)] });
  const original = fixture.transport.getMockImplementation()!;
  let releaseTaskRefresh: ((response: Response) => void) | undefined;
  let holdTaskRefresh = false;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/1' && holdTaskRefresh
    ? new Promise((resolve) => { releaseTaskRefresh = resolve; })
    : original(path, options));

  window.history.replaceState(null, '', '/#planner?taskId=1');
  mount(fixture);
  const detail = await screen.findByRole('region', { name: '할 일 1' });
  await screen.findByRole('heading', { name: '저장된 추천 후보' });
  holdTaskRefresh = true;
  await userEvent.click(screen.getByRole('button', { name: '작업 상태 새로고침' }));
  expect(releaseTaskRefresh).toBeDefined();
  expect(detail).toBeVisible();

  await act(async () => releaseTaskRefresh?.(fixtureJson({}, 403)));
  expect(await screen.findByRole('alert')).toHaveTextContent('접근 권한을 확인해 주세요.');
  expect(detail).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Google Calendar에 등록' })).not.toBeInTheDocument();
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(0);
});

it('분석_저장_직후_서버가_저장한_제외_요일을_상세_화면에_표시한다', async () => {
  const fixture = createTaskFixture();
  const read = fixture.transport.getMockImplementation()!;
  const task = { ...fixtureTask(7, 'UNSCHEDULED', '영어공부'), durationMinutes: 240, excludedDaysOfWeek: ['SUNDAY', 'SATURDAY'] as const };
  fixture.transport.mockImplementation(async (path, options) => {
    if (path === '/tasks/natural-language/submit' && options?.method === 'POST') {
      fixture.setTasks([task]);
      const { scheduledStartAt: _start, scheduledEndAt: _end, ...created } = task;
      return fixtureJson({ kind: 'CREATED', task: created }, 201);
    }
    if (path === '/tasks/7/recommendations' && options?.method === 'POST') {
      return fixtureJson({ message: '추천할 시간이 없어요.', recommendations: [] });
    }
    return read(path, options);
  });
  mount(fixture);
  const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '주말 빼고 영어공부 4시간');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  const detail = await screen.findByRole('region', { name: '영어공부' });
  expect(within(detail).getByText('토·일 제외')).toBeVisible();
  expect(fixture.transport.mock.calls.some(([path]) => path === '/tasks/7')).toBe(true);
  expect(await screen.findByText('조건에 맞는 추천 시간이 없어요')).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST').map(([path]) => path))
    .toEqual(['/tasks/natural-language/submit', '/tasks/7/recommendations']);
});

it.each(['GOOGLE_CALENDAR_FREE_BUSY_FAILED', 'GOOGLE_OAUTH_TOKEN_REFRESH_FAILED'])('추천_%s를_빈_일정이나_추천_없음으로_표시하지_않는다', async (code) => {
  const fixture = createTaskFixture([fixtureTask(1)], { 1: [fixtureRecommendation(1)] }); const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/1/recommendations' ? Promise.resolve(fixtureJson({ code }, 502)) : original(path, options));
  window.history.replaceState(null, '', '/#planner?taskId=1'); mount(fixture);
  await screen.findByText('저장된 추천 근거'); await userEvent.click(screen.getByRole('button', { name: '다시 추천받기' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Google Calendar 일정을 확인하지 못했어요');
  expect(screen.queryByText('저장된 추천 근거')).not.toBeInTheDocument();
  expect(screen.queryByText('조건에 맞는 추천 시간이 없어요')).not.toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: '저장된 작업 상태 확인하기' }));
  expect(await screen.findByText('저장된 추천 근거')).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
});

it('정상적인_후보_없음은_서버_메시지와_함께_표시하며_임의_완화하지_않는다', async () => {
  const fixture = createTaskFixture([fixtureTask(1)]); const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/1/recommendations' ? Promise.resolve(fixtureJson({ message: '필수 시각에 수업이 있어요.', recommendations: [] })) : original(path, options));
  window.history.replaceState(null, '', '/#planner?taskId=1'); mount(fixture);
  await userEvent.click(await screen.findByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByText('조건에 맞는 추천 시간이 없어요')).toBeVisible();
  expect(screen.getByText('필수 시각에 수업이 있어요.')).toBeVisible();
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  expect(screen.queryByText('저장된 추천 이력이 없어요')).not.toBeInTheDocument();
});

it('추천_응답이_유실되면_GET_확인_전_중복_생성을_차단한다', async () => {
  const fixture = createTaskFixture([fixtureTask(1)]); const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/1/recommendations' ? Promise.reject(new TypeError('lost response')) : original(path, options));
  window.history.replaceState(null, '', '/#planner?taskId=1'); mount(fixture);
  await userEvent.click(await screen.findByRole('button', { name: '추천 시간 찾기' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('자동으로 다시 추천하지 않았어요');
  expect(screen.getByRole('button', { name: '추천 시간 찾기' })).toBeDisabled();
  await userEvent.click(screen.getByRole('button', { name: '저장된 작업 상태 확인하기' }));
  await waitFor(() => expect(screen.getByRole('button', { name: '추천 시간 찾기' })).toBeEnabled());
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
});

it('복원과_새로고침은_GET만_실행하고_메시지나_원조건을_추측하지_않는다', async () => {
  const rec = { ...fixtureRecommendation(1), matchType: null }; const fixture = createTaskFixture([fixtureTask(1)], { 1: [rec] });
  window.history.replaceState(null, '', '/#planner?taskId=1'); const view = mount(fixture);
  await screen.findByText('이전 후보 · 유형 정보 없음');
  expect(screen.queryByText('정확히 일치하는 시간대가 존재해요!')).not.toBeInTheDocument();
  view.unmount(); mount(fixture); await screen.findByRole('region', { name: '할 일 1' });
  expect(fixture.transport.mock.calls.some(([, options]) => options?.method === 'POST')).toBe(false);
});

it('추천_중복_클릭과_Task_전환_후_늦은_응답을_차단한다', async () => {
  const fixture = createTaskFixture([fixtureTask(1), fixtureTask(2)]); const original = fixture.transport.getMockImplementation()!;
  let release!: (response: Response) => void;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/1/recommendations' ? new Promise((resolve) => { release = resolve; }) : original(path, options));
  window.history.replaceState(null, '', '/#planner?taskId=1'); mount(fixture);
  await userEvent.dblClick(await screen.findByRole('button', { name: '추천 시간 찾기' }));
  await act(async () => navigateApp('/#planner?taskId=2'));
  await screen.findByRole('region', { name: '할 일 2' });
  await act(async () => release(fixtureJson({ message: '이전 Task 메시지', recommendations: [fixtureRecommendation(1)] })));
  expect(screen.queryByText('이전 Task 메시지')).not.toBeInTheDocument();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/1/recommendations')).toHaveLength(1);
});

it.each(['analysis', 'generation'] as const)('%s_중_로그아웃하면_늦은_성공_응답이_인증화면을_덮지_않는다', async (kind) => {
  const fixture = createTaskFixture([fixtureTask(1)]); const original = fixture.transport.getMockImplementation()!;
  let release!: (response: Response) => void;
  fixture.transport.mockImplementation((path, options) => (path === '/tasks/natural-language/submit' || path === '/tasks/1/recommendations') && options?.method === 'POST'
    ? new Promise((resolve) => { release = resolve; }) : original(path, options));
  window.history.replaceState(null, '', kind === 'analysis' ? '/#planner' : '/#planner?taskId=1'); mount(fixture);
  if (kind === 'analysis') {
    await userEvent.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '공부 1시간');
    await userEvent.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  } else await userEvent.click(await screen.findByRole('button', { name: '추천 시간 찾기' }));
  await act(async () => { localStorage.clear(); window.dispatchEvent(new StorageEvent('storage', { key: null, storageArea: localStorage })); });
  await screen.findByRole('heading', { name: '다시 만나 반가워요.' });
  await act(async () => release(fixtureJson(kind === 'analysis' ? { kind: 'CREATED', task: fixtureTask(7) } : { message: '늦은 추천', recommendations: [fixtureRecommendation(1)] })));
  expect(screen.getByRole('heading', { name: '다시 만나 반가워요.' })).toBeVisible();
  expect(screen.queryByText('늦은 추천')).not.toBeInTheDocument();
  expect(screen.queryByRole('region', { name: '할 일 7' })).not.toBeInTheDocument();
  expect(window.location.pathname).toBe('/login');
});

it.each(['SCHEDULED', 'COMPLETED', 'CANCELED'] as const)('%s_Task는_추천_생성을_제공하지_않는다', async (status) => {
  const fixture = createTaskFixture([fixtureTask(1, status)]); window.history.replaceState(null, '', '/#planner?taskId=1'); mount(fixture);
  await screen.findByRole('region', { name: '할 일 1' });
  expect(screen.queryByRole('button', { name: /추천 시간 찾기|다시 추천받기/ })).not.toBeInTheDocument();
  expect(fixture.transport.mock.calls.some(([, options]) => options?.method === 'POST')).toBe(false);
});

it('서버_rank순을_유지하고_대안_GENERAL_null을_EXACT로_오인하지_않는다', async () => {
  const items = [
    { ...fixtureRecommendation(1, 'PROPOSED', 11), rank: 1, score: 120, matchType: 'DATE_CHANGED' as const },
    { ...fixtureRecommendation(1, 'PROPOSED', 12), rank: 2, score: 140, matchType: 'GENERAL' as const },
    { ...fixtureRecommendation(1, 'PROPOSED', 13), rank: 3, score: 87, matchType: null },
  ];
  const fixture = createTaskFixture([fixtureTask(1)], { 1: [...items].reverse() }); window.history.replaceState(null, '', '/#planner?taskId=1'); mount(fixture);
  const cards = await screen.findAllByRole('article', { name: /추천 후보/ });
  expect(cards.map((card) => card.getAttribute('aria-label'))).toEqual(['추천 후보 1', '추천 후보 2', '추천 후보 3']);
  expect(within(cards[0]).getByText('다른 대안도 있어요')).toBeVisible();
  expect(within(cards[1]).getByText('원조건 없음')).toBeVisible();
  expect(screen.queryByText('정확히 일치하는 시간대가 존재해요!')).not.toBeInTheDocument();
  expect(screen.queryByText('140')).not.toBeInTheDocument();
  expect(screen.getByText(/후보 비교 점수예요/)).toBeVisible();
});

it('필수_선호_허용기간_마감과_정확시각은_서버에_저장된_값으로_표시한다', async () => {
  const task = { ...fixtureTask(1), preferredDate: '2026-10-29', preferredStartTime: '19:10:00', preferredTimeRange: 'EVENING',
    dateRequired: false, timeRequired: true, preferredStartDate: '2026-10-26', preferredEndDate: '2026-11-01', deadline: '2026-10-31' };
  window.history.replaceState(null, '', '/#planner?taskId=1'); mount(createTaskFixture([task]));
  const detail = await screen.findByRole('region', { name: '할 일 1' });
  expect(within(detail).getByText('선호 날짜 · 대안 가능')).toBeVisible();
  expect(within(detail).getByText('필수 시간')).toBeVisible();
  expect(within(detail).getByText('19:10:00 · 저녁')).toBeVisible();
  expect(within(detail).getByText('2026-10-26 ~ 2026-11-01')).toBeVisible();
  expect(within(detail).getByText('2026-10-31')).toBeVisible();
});

it('원조건이_여러개여도_서버_유형대로_표시하고_없는_대안을_만들지_않는다', async () => {
  const candidates = [1, 2, 3].map((rank) => ({ ...fixtureRecommendation(1, 'PROPOSED', rank), rank, matchType: 'EXACT' as const }));
  window.history.replaceState(null, '', '/#planner?taskId=1'); mount(createTaskFixture([fixtureTask(1)], { 1: candidates }));
  expect(await screen.findAllByText('정확히 일치하는 시간대가 존재해요!')).toHaveLength(3);
  expect(screen.queryByText('다른 대안도 있어요')).not.toBeInTheDocument();
});

function planningFixture() {
  const fixture = createTaskFixture(); const read = fixture.transport.getMockImplementation()!;
  const task = { ...fixtureTask(7), title: '알고리즘 공부', preferredDate: '2026-10-29', preferredStartTime: '19:10:00', preferredTimeRange: 'EVENING', dateRequired: false, timeRequired: true };
  fixture.transport.mockImplementation(async (path, options) => {
    const matched = String(path).match(/^\/tasks\/(31|32)(\/recommendations\?includeHistory=true)?$/);
    if (matched) {
      const id = Number(matched[1]);
      const start = id === 31 ? rescheduleTarget.currentStartAt : '2026-10-27T14:00:00';
      const end = id === 31 ? rescheduleTarget.currentEndAt : '2026-10-27T15:00:00';
      const existing = { ...fixtureTask(id, 'SCHEDULED', '독서 모임'), durationMinutes: id === 31 ? 120 : 60,
        scheduledStartAt: start, scheduledEndAt: end };
      return fixtureJson(matched[2] ? [{ ...fixtureRecommendation(id, 'SYNCED'), recommendedStartAt: start,
        recommendedEndAt: end, scheduleRevision: rescheduleTarget.scheduleRevision }] : existing);
    }
    if (path === '/tasks/natural-language/submit' && options?.method === 'POST') {
      fixture.setTasks([task]); const { scheduledStartAt: _start, scheduledEndAt: _end, ...created } = task;
      return fixtureJson({ kind: 'CREATED', task: created }, 201);
    }
    if (path === '/tasks/7/recommendations' && options?.method === 'POST') {
      const candidates = [{ ...fixtureRecommendation(7, 'PROPOSED', 72), rank: 2, score: 103, fitScore: 88.8, matchType: 'DATE_CHANGED' as const },
        { ...fixtureRecommendation(7, 'PROPOSED', 71), rank: 1, score: 95, fitScore: 91.4, matchType: 'EXACT' as const }];
      fixture.histories[7] = candidates;
      return fixtureJson({ message: '서버에서 확인한 추천 안내', recommendations: candidates });
    }
    return read(path, options);
  });
  return fixture;
}
function mount(fixture = planningFixture()) {
  return { ...fixture, ...render(<AppRoutes client={new AuthClient(localStorage, fixture.transport)} />) };
}

it('자동_추천_후_상세_재조회가_늦어도_카드를_유지하고_한_번만_추천한다', async () => {
  const fixture = planningFixture();
  const original = fixture.transport.getMockImplementation()!;
  let finishRecommendation!: () => Promise<void>;
  let releaseTaskRefresh: ((response: Response) => void) | undefined;
  let recommendationCompleted = false;
  fixture.transport.mockImplementation((path, options) => {
    if (path === '/tasks/7' && recommendationCompleted) {
      return new Promise((resolve) => { releaseTaskRefresh = resolve; });
    }
    if (path === '/tasks/7/recommendations' && options?.method === 'POST') {
      return new Promise((resolve, reject) => {
        finishRecommendation = async () => {
          recommendationCompleted = true;
          await original(path, options).then(resolve, reject);
        };
      });
    }
    return original(path, options);
  });
  render(<AppRoutes client={new AuthClient(localStorage, fixture.transport)} />, { reactStrictMode: true });
  const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '목요일 19시 10분에 알고리즘 공부 1시간');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  const detail = await screen.findByRole('region', { name: '알고리즘 공부' });
  expect(detail).toBeVisible();
  expect(window.location.hash).toBe('#planner?taskId=7');
  expect(screen.getByText('19:10:00 · 저녁')).toBeVisible();
  expect(await screen.findByRole('button', { name: '가능한 시간 찾는 중…' })).toBeDisabled();
  expect(screen.queryByRole('button', { name: '이 시간 선택' })).not.toBeInTheDocument();
  await act(async () => finishRecommendation());
  expect(releaseTaskRefresh).toBeDefined();
  expect(screen.getByRole('region', { name: '알고리즘 공부' })).toBe(detail);
  expect(screen.getByText(/최신 상태를 확인 중이에요/)).toBeVisible();
  expect(await screen.findByText('서버에서 확인한 추천 안내')).toBeVisible();
  expect(await screen.findByText('정확히 일치하는 시간대가 존재해요!')).toBeVisible();
  expect(screen.getByText('다른 대안도 있어요')).toBeVisible();
  expect(within(detail).getByText('19:10:00 · 저녁')).toBeVisible();
  expect(within(detail).getByRole('button', { name: '다시 추천받기' })).toBeDisabled();
  for (const button of screen.getAllByRole('button', { name: '이 시간 선택' })) expect(button).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Google Calendar에 등록' })).toBeDisabled();

  const refreshedTask = await (await original('/tasks/7')).json();
  await act(async () => releaseTaskRefresh?.(fixtureJson({ ...refreshedTask, title: '갱신된 알고리즘 공부' })));
  expect(screen.getByRole('region', { name: '갱신된 알고리즘 공부' })).toBe(detail);
  expect(screen.queryByText(/최신 상태를 확인 중이에요/)).not.toBeInTheDocument();
  expect(within(detail).getByRole('button', { name: '다시 추천받기' })).toBeEnabled();
  expect(screen.getAllByLabelText(/추천 적합도/).map((node) => node.textContent)).toEqual(['91.4점추천 적합도', '88.8점추천 적합도']);
  expect(fixture.transport.mock.calls.filter(([, options]) => options?.method === 'POST').map(([path]) => path))
    .toEqual(['/tasks/natural-language/submit', '/tasks/7/recommendations']);
});

function naturalMoveFixture(scheduleRevision: string | null = rescheduleTarget.scheduleRevision) {
  const task = { ...fixtureTask(31, 'SCHEDULED', '독서 모임'), durationMinutes: 120,
    scheduledStartAt: rescheduleTarget.currentStartAt, scheduledEndAt: rescheduleTarget.currentEndAt };
  const sync = { ...fixtureRecommendation(31, 'SYNCED'), recommendedStartAt: task.scheduledStartAt,
    recommendedEndAt: task.scheduledEndAt, scheduleRevision };
  const fixture = createTaskFixture([task], { 31: [sync] });
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => {
    if (path === '/tasks/natural-language/submit') return Promise.resolve(fixtureJson(rescheduleResponse));
    if (path === '/tasks/reschedule/targets') return Promise.resolve(fixtureJson({ candidates: [{ ...rescheduleTarget, scheduleRevision }], total: 1, hasPendingChange: false }));
    if (path === '/tasks/31/reschedule') {
      fixture.setTasks([{ ...task, scheduledStartAt: '2026-10-26T20:00:00', scheduledEndAt: '2026-10-26T22:00:00' }]);
      return Promise.resolve(fixtureJson({ outcome: 'CHANGED' }));
    }
    return original(path, options);
  });
  return { ...fixture, task, sync };
}

async function openNaturalMove(fixture: ReturnType<typeof naturalMoveFixture>) {
  mount(fixture);
  const user = userEvent.setup();
  await user.type(await screen.findByLabelText('어떤 일정을 계획하고 있나요?'), '독서 모임 저녁 8시로 바꿔줘');
  await user.click(screen.getByRole('button', { name: '추천 시간 찾기' }));
  await user.click(await screen.findByRole('button', { name: '변경 내용 확인' }));
  return user;
}

it('자연어_변경은_기존_두_시간을_유지하고_미리보기_닫기까지_일정을_변경하지_않는다', async () => {
  const fixture = naturalMoveFixture();
  const user = await openNaturalMove(fixture);
  const dialog = await screen.findByRole('dialog');
  expect(dialog).toHaveTextContent('19:00');
  expect(dialog).toHaveTextContent('20:00');
  expect(dialog).toHaveTextContent('22:00');
  expect(dialog).toHaveTextContent('120분');
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/31/reschedule')).toHaveLength(0);
  await user.click(within(dialog).getByRole('button', { name: '돌아가기' }));
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/31/reschedule')).toHaveLength(0);
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit')).toHaveLength(1);
});

it('최종_확인_버튼에서만_선택한_일정과_시각과_버전을_한번_전송한다', async () => {
  const fixture = naturalMoveFixture();
  const user = await openNaturalMove(fixture);
  const dialog = await screen.findByRole('dialog');
  await user.dblClick(within(dialog).getByRole('button', { name: '이 시간으로 변경' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const writes = fixture.transport.mock.calls.filter(([path]) => path === '/tasks/31/reschedule');
  expect(writes).toHaveLength(1);
  expect(JSON.parse(String(writes[0][1]?.body))).toEqual({ startAt: '2026-10-26T20:00', expectedRevision: rescheduleTarget.scheduleRevision });
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/natural-language/submit')).toHaveLength(1);
  expect(fixture.transport.mock.calls.filter(([path, options]) => String(path).includes('/recommendations') && options?.method === 'POST')).toHaveLength(0);
});

it.each(['시각', '버전', '소요시간'] as const)('선택한_일정의_%s이_달라졌으면_미리보기를_막고_재선택을_요청한다', async (field) => {
  const fixture = naturalMoveFixture();
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => {
    if (path === '/tasks/31') return Promise.resolve(fixtureJson({ ...fixture.task,
      ...(field === '시각' ? { scheduledStartAt: '2026-10-26T18:00:00', scheduledEndAt: '2026-10-26T20:00:00' } : {}),
      ...(field === '소요시간' ? { durationMinutes: 60 } : {}) }));
    if (path === '/tasks/31/recommendations?includeHistory=true' && field === '버전') return Promise.resolve(fixtureJson([{ ...fixture.sync, scheduleRevision: null }]));
    return original(path, options);
  });
  await openNaturalMove(fixture);
  expect(await screen.findByText('다른 곳에서 일정 상태가 바뀌었어요. 다시 선택해 주세요.')).toBeVisible();
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/31/reschedule')).toHaveLength(0);
});

it('변경_응답이_유실되어도_서버의_변경_완료를_조회하고_다시_전송하지_않는다', async () => {
  const fixture = naturalMoveFixture();
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation(async (path, options) => {
    const response = await original(path, options);
    if (path === '/tasks/31/reschedule') throw new TypeError('response lost');
    return response;
  });
  const user = await openNaturalMove(fixture);
  await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: '이 시간으로 변경' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/31/reschedule')).toHaveLength(1);
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/31')).toHaveLength(2);
});

it('변경_최종_충돌은_기존_일정을_유지하고_자동으로_재전송하지_않는다', async () => {
  const fixture = naturalMoveFixture();
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/31/reschedule'
    ? Promise.resolve(fixtureJson({ code: 'TASK_RESCHEDULE_CONFLICT' }, 409)) : original(path, options));
  const user = await openNaturalMove(fixture);
  const dialog = await screen.findByRole('dialog');
  await user.click(within(dialog).getByRole('button', { name: '이 시간으로 변경' }));
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('다른 일정이 있거나');
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/31/reschedule')).toHaveLength(1);
  expect(dialog).toHaveTextContent('19:00');
});

it('첫_변경_응답과_조회가_유실되어도_새_버전으로_결과만_확인하고_재전송하지_않는다', async () => {
  const fixture = naturalMoveFixture(null);
  const original = fixture.transport.getMockImplementation()!;
  const revision = '3002cab2-bbf9-4f8f-8f91-5ef54ef677ca';
  const checkPath = `/tasks/31/reschedule/${revision}/check`;
  let disconnected = false;
  fixture.transport.mockImplementation((path, options) => {
    if (path === '/tasks/31/reschedule') {
      disconnected = true;
      return Promise.reject(new TypeError('write response lost'));
    }
    if (disconnected && (path === '/tasks/31' || path === '/tasks/31/recommendations?includeHistory=true')) {
      return Promise.reject(new TypeError('read unavailable'));
    }
    if (path === checkPath) return Promise.resolve(fixtureJson({ outcome: 'CHANGED' }));
    return original(path, options);
  });
  const user = await openNaturalMove(fixture);
  const dialog = await screen.findByRole('dialog');
  const confirm = () => within(dialog).getByRole('button', { name: '변경 결과 다시 확인' });
  await user.click(within(dialog).getByRole('button', { name: '이 시간으로 변경' }));
  await within(dialog).findByRole('button', { name: '변경 결과 다시 확인' });
  expect(within(dialog).queryByRole('button', { name: '같은 시간으로 다시 시도' })).not.toBeInTheDocument();

  disconnected = false;
  await user.click(confirm());
  expect(fixture.transport.mock.calls.some(([path]) => String(path).endsWith('/check'))).toBe(false);
  expect(within(dialog).queryByRole('button', { name: '이 시간으로 변경' })).not.toBeInTheDocument();

  fixture.histories[31] = [{ ...fixture.sync, scheduleRevision: revision, pendingRescheduleStartAt: '2026-10-26T20:00:00' }];
  await user.click(confirm());
  expect(await screen.findByText('일정 시간을 변경했어요. Google Calendar에도 반영됐어요.')).toBeVisible();
  const requests = fixture.transport.mock.calls.filter(([path]) => String(path).startsWith('/tasks/31/reschedule'));
  expect(requests.map(([path]) => path)).toEqual(['/tasks/31/reschedule', checkPath]);
  expect(JSON.parse(String(requests[0][1]?.body)).expectedRevision).toBeNull();
});


it('홈에서_변경을_확정하면_나의_일정과_확정_목록이_서버의_시간으로_함께_갱신된다', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2026-10-26T10:00:00+09:00'));
  try {
    window.history.replaceState(null, '', '/#home');
    const fixture = naturalMoveFixture();
    const user = await openNaturalMove(fixture);
    const panel = within(screen.getByRole('region', { name: '나의 일정' }));
    const list = within(screen.getByRole('region', { name: '확정된 일정' }));
    expect(panel.getByRole('link', { name: '확정 일정 독서 모임, 19:00–21:00' })).toBeVisible();
    expect(list.getByText('19:00–21:00')).toBeVisible();

    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: '이 시간으로 변경' }));

    expect(await panel.findByRole('link', { name: '확정 일정 독서 모임, 20:00–22:00' })).toBeVisible();
    expect(await list.findByText('20:00–22:00')).toBeVisible();
    expect(window.location.hash).toBe('#home');
    expect(screen.getByRole('link', { name: '변경한 일정 보기' })).toHaveAttribute('href', '/#planner?taskId=31');
  } finally {
    vi.useRealTimers();
  }
});

it.each([
  [{ date: '2026-10-27', startTime: null, relativeMinutes: null }, '10월 27일', '19:00–21:00'],
  [{ date: null, startTime: null, relativeMinutes: -30 }, '10월 26일', '18:30–20:30'],
] as const)('날짜만_바꾸거나_상대_이동을_요청하면_기존_일정으로_변경안을_계산한다', async (change, date, timeRange) => {
  const fixture = naturalMoveFixture();
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson({ ...rescheduleResponse, reschedule: { ...rescheduleResponse.reschedule, change } }))
    : original(path, options));
  await openNaturalMove(fixture);
  const dialog = within(await screen.findByRole('dialog'));
  expect(dialog.getByText(new RegExp(date + '.*' + timeRange))).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks/31/reschedule')).toHaveLength(0);
});


it('새_시각이_미정이면_기존_시간을_변경안으로_보여주지_않고_직접_선택을_요청한다', async () => {
  const fixture = naturalMoveFixture();
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/natural-language/submit'
    ? Promise.resolve(fixtureJson({ ...rescheduleResponse, reschedule: {
      ...rescheduleResponse.reschedule, change: { date: null, startTime: null, relativeMinutes: null },
    } }))
    : original(path, options));
  await openNaturalMove(fixture);
  const dialog = within(await screen.findByRole('dialog'));
  expect(dialog.getByText('새 날짜와 시작 시간을 골라 주세요.')).toBeVisible();
  expect(dialog.queryByText('변경할 일정')).not.toBeInTheDocument();
  expect(dialog.getByRole('button', { name: '이 시간으로 변경' })).toBeDisabled();
  expect(dialog.getByLabelText('날짜')).toHaveFocus();
  expect(fixture.transport.mock.calls.some(([path]) => path === '/tasks/31/reschedule')).toBe(false);
});

it('확정_직전에_일정이_바뀌어_거절되면_결과_미확인으로_표시하지_않는다', async () => {
  const fixture = naturalMoveFixture();
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation((path, options) => path === '/tasks/31/reschedule'
    ? Promise.resolve(fixtureJson({ code: 'TASK_RESCHEDULE_STALE' }, 409)) : original(path, options));
  const user = await openNaturalMove(fixture);
  const dialog = within(await screen.findByRole('dialog'));
  await user.click(dialog.getByRole('button', { name: '이 시간으로 변경' }));
  expect(await dialog.findByRole('alert')).toHaveTextContent('다른 곳에서 일정 상태가 바뀌었어요.');
  expect(dialog.queryByRole('button', { name: '변경 결과 다시 확인' })).not.toBeInTheDocument();
  expect(dialog.queryByRole('button', { name: '이 시간으로 변경' })).not.toBeInTheDocument();
});

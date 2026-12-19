import { act, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { AppRoutes } from '@/app/components/app-routes';
import { AuthClient } from '@/features/auth/api/auth-client';
import { AUTH_STORAGE_KEYS } from '@/features/auth/auth.constants';
import type { TimetableSlot } from '@/features/timetable/timetable.types';
import { fixtureJson } from '@/test/settings-api-fixture';
import { createTaskFixture, fixtureRecommendation, fixtureTask } from '@/test/task-api-fixture';

const slot: TimetableSlot = {
  id: 1, subjectName: '데이터베이스', dayOfWeek: 'MONDAY', startTime: '10:30:00', endTime: '12:00:00',
  color: 'APRICOT', location: '공학관',
};
const task = fixtureTask(1, 'SCHEDULED', '알고리즘 스터디');

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
  vi.setSystemTime(new Date('2026-10-25T15:01:00Z')); // 서울 월요일 00:01
  localStorage.clear();
  localStorage.setItem(AUTH_STORAGE_KEYS.accessToken, 'fixture-access');
  window.history.replaceState(null, '', '/#home');
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {});
});
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

function mount(fixture = createTaskFixture([task]), slots = [slot]) {
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation(async (path, options) => {
    if (path === '/timetable-slots') return fixtureJson(slots);
    if (path === '/timetable-slots/1') return fixtureJson(slot);
    return original(path, options);
  });
  render(<AppRoutes client={new AuthClient(localStorage, fixture.transport)} />);
  return fixture;
}
const schedule = async () => within(await screen.findByRole('region', { name: '나의 일정' }));

it('서울_오늘에_수업과_확정_일정만_시간순으로_표시하고_각_상세로_연결한다', async () => {
  const early = { ...task, id: 2, title: '조깅', scheduledStartAt: '2026-10-26T08:00', scheduledEndAt: '2026-10-26T09:00' };
  const other = (['UNSCHEDULED', 'COMPLETED', 'CANCELED'] as const).map((status, i) =>
    ({ ...task, id: i + 3, title: status, status }));
  const fixture = mount(createTaskFixture([task, ...other, early]));
  const panel = await schedule();
  expect(await panel.findByText('오늘, 10월 26일 월요일')).toBeVisible();
  expect(await panel.findByText('3개 일정')).toBeVisible();
  expect(screen.queryByRole('heading', { name: '이번 주 수업' })).not.toBeInTheDocument();
  expect(panel.getAllByRole('listitem').map(row => row.querySelector('strong')?.textContent))
    .toEqual(['조깅', '데이터베이스', '알고리즘 스터디']);
  expect(panel.getByRole('link', { name: /알고리즘 스터디/ })).toHaveAttribute('href', '/#planner?taskId=1');
  const course = panel.getByRole('button', { name: /데이터베이스/ });
  expect(within(course).getByText('수업')).toHaveClass('color-apricot');
  await userEvent.click(course);
  const dialog = await screen.findByRole('dialog', { name: '데이터베이스' });
  expect(within(dialog).getByText('공학관')).toBeVisible();
  await userEvent.click(within(dialog).getByText('닫기'));
  expect(course).toHaveFocus();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/timetable-slots')).toHaveLength(1);
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks')).toHaveLength(1);
});

it('서울_기준_진행_중인_일정은_바로_보이고_종료한_일정은_접힌_목록에서_볼_수_있다', async () => {
  const ongoing = {
    ...task, id: 2, title: '진행 중인 일정',
    scheduledStartAt: '2026-10-25T23:40', scheduledEndAt: '2026-10-26T00:10',
  };
  const ended = {
    ...ongoing, id: 3, title: '끝난 일정',
    scheduledEndAt: '2026-10-26T00:01',
  };
  mount(createTaskFixture([ended, task, ongoing], { 3: [fixtureRecommendation(3, 'CANCEL_PENDING')] }));
  const management = within(await screen.findByRole('region', { name: '확정된 일정' }));
  const upcoming = within(await management.findByRole('list', { name: '다가오는 일정' }));
  expect(upcoming.getAllByRole('link').map(link => link.textContent)).toEqual([ongoing.title, task.title]);
  expect(management.queryByRole('link', { name: ended.title })).not.toBeInTheDocument();
  await userEvent.click(management.getByText('지난 일정', { selector: 'summary' }));
  const history = within(management.getByRole('list', { name: '지난 일정' }));
  expect(history.getByRole('link', { name: ended.title })).toHaveAttribute('href', '/#planner?taskId=3');

  await userEvent.click(management.getByRole('button', { name: '일정 목록 새로고침' }));
  expect(await management.findByRole('link', { name: ended.title })).toBeVisible();
});

it('주간으로_전환하고_주말과_다음_주를_봐도_입력과_소요_시간을_유지하고_추가_조회하지_않는다', async () => {
  const fixture = mount(createTaskFixture([task]), [slot,
    { ...slot, id: 2, color: 'MINT', dayOfWeek: 'SATURDAY' },
    { ...slot, id: 3, dayOfWeek: 'SUNDAY', subjectName: '일요일 실습' },
  ]);
  const panel = await schedule();
  await panel.findByText('2개 일정');
  const input = screen.getByRole('textbox', { name: /어떤 일정/ });
  await userEvent.type(input, '과제하기');
  await userEvent.click(screen.getByRole('button', { name: '2시간' }));
  const calls = fixture.transport.mock.calls.length;
  await userEvent.click(panel.getByRole('button', { name: '주간 보기' }));
  const week = within(panel.getByRole('group', { name: '주간 일정' }));
  expect(week.getAllByRole('button', { name: /데이터베이스/ })[1]).toHaveClass('color-mint');
  expect(week.getByText('일요일 실습')).toBeVisible();
  expect(week.getByText('알고리즘 스터디')).toBeVisible();
  await userEvent.click(panel.getByRole('button', { name: /11월 1일 일요일/ }));
  expect(panel.getByText('1개 일정')).toBeVisible();
  expect(panel.getByText('일요일 실습')).toBeVisible();
  await userEvent.click(panel.getByRole('button', { name: '다음 주' }));
  expect(panel.getByText('11월 8일 일요일')).toBeVisible();
  expect(panel.getByText('일요일 실습')).toBeVisible();
  await userEvent.click(panel.getByRole('button', { name: /11월 2일 월요일/ }));
  expect(panel.queryByText('알고리즘 스터디')).toBeNull();
  await userEvent.click(panel.getByRole('button', { name: '오늘' }));
  expect(panel.getByText('알고리즘 스터디')).toBeVisible();
  expect(input).toHaveValue('과제하기');
  expect(screen.getByRole('button', { name: '2시간' })).toHaveAttribute('aria-pressed', 'true');
  expect(fixture.transport.mock.calls).toHaveLength(calls);
});

it('연말_자정을_걸치는_일정은_양일에_나누고_자정에_끝난_일정은_다음날_표시하지_않는다', async () => {
  vi.setSystemTime(new Date('2026-12-31T11:00:00+09:00'));
  const night = { ...task, scheduledStartAt: '2026-12-31T23:30', scheduledEndAt: '2027-01-01T00:30' };
  mount(createTaskFixture([night, { ...night, id: 2, title: '자정 종료', scheduledEndAt: '2027-01-01T00:00:00' }]), []);
  const panel = await schedule();
  await panel.findByText('2개 일정');
  expect(panel.getAllByText('24:00')).toHaveLength(2);
  await userEvent.click(panel.getByRole('button', { name: '주간 보기' }));
  const week = within(panel.getByRole('group', { name: '주간 일정' }));
  expect(week.getAllByRole('link', { name: /23:30–24:00/ }).map(link => link.style.left)).toEqual(['0%', '50%']);
  expect(week.getByRole('link', { name: /00:00–00:30/ })).toBeVisible();
  await userEvent.click(panel.getByRole('button', { name: '일별 보기' }));
  await userEvent.click(panel.getByRole('button', { name: /1월 1일 금요일/ }));
  expect(panel.getByText('1개 일정')).toBeVisible();
  expect(panel.queryByText('자정 종료')).toBeNull();
  expect(panel.getByRole('link', { name: /00:00–00:30/ })).toBeVisible();
});

it('확정_일정_조회에_실패해도_수업은_보이고_재조회_전까지_빈_날로_단정하지_않는다', async () => {
  const fixture = createTaskFixture([task]);
  const original = fixture.transport.getMockImplementation()!;
  let failed = true;
  fixture.transport.mockImplementation(async (path, options) => path === '/tasks' && failed ? fixtureJson({}, 500) : original(path, options));
  mount(fixture);
  const panel = await schedule();
  expect(await panel.findByText('데이터베이스')).toBeVisible();
  await userEvent.click(panel.getByRole('button', { name: /27일 화요일/ }));
  expect(panel.queryByText('이날은 표시할 일정이 없어요.')).toBeNull();
  failed = false;
  await userEvent.click(panel.getByRole('button', { name: '확정 일정 다시 불러오기' }));
  expect(await panel.findByText('이날은 표시할 일정이 없어요.')).toBeVisible();
  await userEvent.click(panel.getByRole('button', { name: '이전 주' }));
  expect(panel.getByText('10월 20일 화요일')).toBeVisible();
  await userEvent.click(panel.getByRole('button', { name: '오늘' }));
  expect(panel.getByText('2개 일정')).toBeVisible();
});

it('시간표_조회에_실패해도_확정_일정을_유지하고_시간표만_다시_읽는다', async () => {
  const fixture = createTaskFixture([task]);
  const original = fixture.transport.getMockImplementation()!;
  let attempts = 0;
  fixture.transport.mockImplementation(async (path, options) => {
    if (path === '/timetable-slots') return ++attempts === 1 ? fixtureJson({}, 503) : fixtureJson([slot]);
    return original(path, options);
  });
  render(<AppRoutes client={new AuthClient(localStorage, fixture.transport)} />);
  const panel = await schedule();
  expect(await panel.findByText(task.title)).toBeVisible();
  expect(panel.queryByText('1개 일정')).toBeNull();
  await userEvent.click(await panel.findByRole('button', { name: '수업 다시 불러오기' }));
  expect(await panel.findByText('2개 일정')).toBeVisible();
  expect(panel.getByText(slot.subjectName)).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([path]) => path === '/tasks')).toHaveLength(1);
  expect(attempts).toBe(2);
});

it('홈을_열어둔_채_서울_자정을_지나면_오늘이_다음_주로_바뀌고_짧은_일정도_보인다', async () => {
  vi.setSystemTime(new Date('2026-10-25T23:59:30+09:00'));
  const night = { ...task, scheduledStartAt: '2026-10-25T23:50', scheduledEndAt: '2026-10-26T00:20' };
  mount(createTaskFixture([night]));
  const panel = await schedule();
  expect(await panel.findByRole('link', { name: /23:50–24:00/ })).toBeVisible();
  await userEvent.click(panel.getByRole('button', { name: '주간 보기' }));
  const late = panel.getByRole('link', { name: /23:50–24:00/ });
  const height = Number.parseFloat(late.style.height);
  expect(height * 15 / 100).toBeCloseTo(0.5); // 09시~24시 화면에서 최소 30분 분량의 표시 영역
  expect(Number.parseFloat(late.style.top) + height).toBeCloseTo(100);
  act(() => { vi.advanceTimersByTime(60000); });
  expect(panel.getByRole('link', { name: /00:00–00:20/ })).toBeVisible();
  expect(panel.queryByRole('link', { name: /23:50/ })).toBeNull();
  await userEvent.click(panel.getByRole('button', { name: '일별 보기' }));
  expect(panel.getByText('오늘, 10월 26일 월요일')).toBeVisible();
  expect(panel.getByText('2개 일정')).toBeVisible();
});

it('홈의_시간_변경을_확정하면_일정이_자동_갱신되고_취소하면_패널에서도_사라진다', async () => {
  const rec = fixtureRecommendation(1, 'SYNCED');
  const fixture = createTaskFixture([task], { 1: [rec] });
  fixture.setConnected(true);
  const eventsPath = '/api/calendar/events?weekStart=2026-10-26';
  let current: typeof task | null = task;
  const original = fixture.transport.getMockImplementation()!;
  fixture.transport.mockImplementation(async (path, options) => {
    if (path === eventsPath) return fixtureJson({ weekStart: '2026-10-26', items: current ? [{
      key: 'g0', title: current.title, kind: 'TIMED', linkedTaskId: current.id, busy: true,
      startAt: current.scheduledStartAt + '+09:00', endAt: current.scheduledEndAt + '+09:00',
    }] : [] });
    if (path === '/tasks/1/reschedule' && options?.method === 'POST') {
      const moved = { ...task, scheduledStartAt: '2026-10-26T19:30', scheduledEndAt: '2026-10-26T20:30' };
      current = moved;
      fixture.setTasks([moved]);
      fixture.histories[1] = [{ ...rec, rescheduledStartAt: moved.scheduledStartAt, rescheduledEndAt: moved.scheduledEndAt }];
      return fixtureJson({ outcome: 'CHANGED' });
    }
    if (path === '/tasks/1/cancel' && options?.method === 'POST') {
      current = null;
      fixture.setTasks([fixtureTask(1, 'CANCELED')]);
      return new Response(null, { status: 204 });
    }
    return original(path, options);
  });
  mount(fixture);
  const panel = await schedule();
  expect(await panel.findByText('19:00')).toBeVisible();
  await userEvent.click(await screen.findByRole('button', { name: '시간 변경' }));
  await userEvent.click(screen.getByRole('button', { name: '30분 늦추기' }));
  expect(panel.getByText('19:00')).toBeVisible();
  await userEvent.click(screen.getByRole('button', { name: '이 시간으로 변경' }));
  expect(await screen.findByText('일정 시간을 변경했어요.')).toBeVisible();
  expect(await panel.findByText('19:30')).toBeVisible();
  expect(panel.getByText('20:30')).toBeVisible();
  expect(panel.queryByText('19:00')).toBeNull();
  expect(await panel.findByText('2개 일정')).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([path]) => path === eventsPath)).toHaveLength(2);
  await userEvent.click(await screen.findByRole('button', { name: '일정 취소' }));
  await userEvent.click(screen.getByRole('button', { name: '취소 확정' }));
  expect(await screen.findByText('일정을 취소했어요.')).toBeVisible();
  expect(await panel.findByText('1개 일정')).toBeVisible();
  expect(panel.queryByText(task.title)).toBeNull();
  expect(fixture.transport.mock.calls.filter(([path]) => path === eventsPath)).toHaveLength(3);
});

it('취소_응답을_기다리는_중_종료_시각이_지나도_두_목록을_갱신한다', async () => {
  vi.setSystemTime(new Date('2026-10-26T19:59:30+09:00'));
  const fixture = createTaskFixture([task], { 1: [fixtureRecommendation(1, 'SYNCED')] });
  const original = fixture.transport.getMockImplementation()!;
  let finishCancel!: (response: Response) => void;
  const canceled = new Promise<Response>(resolve => { finishCancel = resolve; });
  fixture.transport.mockImplementation((path, options) =>
    path === '/tasks/1/cancel' ? canceled : original(path, options));
  mount(fixture);
  const management = within(await screen.findByRole('region', { name: '확정된 일정' }));
  await userEvent.click(await management.findByRole('button', { name: '일정 취소' }));
  await userEvent.click(management.getByRole('button', { name: '취소 확정' }));
  expect(management.getByText('취소 결과를 확인 중이에요.')).toBeVisible();

  act(() => { vi.advanceTimersByTime(60_000); });
  expect(management.getByText('취소 결과를 확인 중이에요.')).toBeVisible();
  fixture.setTasks([]);
  finishCancel(new Response(null, { status: 204 }));
  expect(await management.findByText('일정을 취소했어요.')).toBeVisible();
  expect(await management.findByText('아직 확정된 일정이 없어요')).toBeVisible();
  expect((await schedule()).queryByRole('link', { name: /알고리즘 스터디/ })).not.toBeInTheDocument();
});

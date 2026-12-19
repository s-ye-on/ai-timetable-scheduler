import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { AppRoutes } from '@/app/components/app-routes';
import { AuthClient } from '@/features/auth/api/auth-client';
import { AUTH_STORAGE_KEYS } from '@/features/auth/auth.constants';
import { fixtureJson } from '@/test/settings-api-fixture';
import { createTaskFixture, fixtureTask } from '@/test/task-api-fixture';

const monday = '2026-10-26';
const task = fixtureTask(1, 'SCHEDULED', '독서 모임');
const event = { key: 'g0', kind: 'TIMED', title: '독서 모임', busy: true, linkedTaskId: null,
  startAt: monday + 'T19:00:00+09:00', endAt: monday + 'T20:00:00+09:00' };
const holiday = { key: 'g1', kind: 'ALL_DAY', title: '전시 기간', busy: false, linkedTaskId: null,
  startDate: '2026-10-25', endDateExclusive: '2026-10-28' };
const week = (...items: unknown[]) => fixtureJson({ weekStart: monday, items });
const fail = (code = 'GOOGLE_CALENDAR_LIST_FAILED') => fixtureJson({ code }, 502);
const panel = async () => within(await screen.findByRole('region', { name: '나의 일정' }));

function pendingResponse() {
  let resolve!: (response: Response) => void;
  const promise = new Promise<Response>(done => { resolve = done; });
  return { promise, resolve };
}
const eventsPath = '/api/calendar/events?weekStart=';

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date(monday + 'T09:00:00+09:00'));
  localStorage.clear();
  localStorage.setItem(AUTH_STORAGE_KEYS.accessToken, 'first-user');
  window.history.replaceState(null, '', '/#home');
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {});
});
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

function mount(load: (date: string) => Response | Promise<Response>, tasks = [task], connected = true,
  override?: (url: string) => Response | undefined) {
  const fixture = createTaskFixture(tasks);
  fixture.setConnected(connected);
  const original = fixture.transport.getMockImplementation()!;
  const request = vi.fn(load);
  fixture.transport.mockImplementation(async (path, options) => {
    const url = String(path);
    if (url.startsWith(eventsPath)) return request(url.slice(eventsPath.length));
    return override?.(url) ?? original(path, options);
  });
  render(<AppRoutes client={new AuthClient(localStorage, fixture.transport)} />);
  return { ...fixture, request };
}

it('같은_연결과_시간만_합치고_동명_동시각의_별도_일정과_수업은_유지한다', async () => {
  const fixture = mount(() => week({ ...event, linkedTaskId: 1 }, { ...event, key: 'g2' }), [task], true,
    url => url === '/timetable-slots' ? fixtureJson([{ id: 1, subjectName: task.title, dayOfWeek: 'MONDAY',
      startTime: '19:00', endTime: '20:00', color: 'APRICOT', location: null }]) : undefined);
  const view = await panel();
  expect(await view.findByText('3개 일정')).toBeVisible();
  expect(view.getAllByText(task.title)).toHaveLength(3);
  expect(view.getByRole('link', { name: /확정 일정 독서 모임/ })).toHaveAttribute('href', '/#planner?taskId=1');
  expect(view.getByRole('button', { name: /수업 독서 모임/ })).toBeVisible();
  expect(view.getByRole('group', { name: /Google 독서 모임/ }).closest('a, button')).toBeNull();
  await userEvent.click(view.getByText('주간 보기'));
  const grid = within(view.getByRole('group', { name: '주간 일정' }));
  expect(grid.getAllByText(task.title)).toHaveLength(3);
  const google = grid.getByRole('button', { name: /Google 독서 모임.*일별 보기/ });
  expect(google.style.width).toMatch(/^33\./);
  await userEvent.click(google);
  expect(view.getByRole('group', { name: /Google 독서 모임/ })).toBeVisible();
  expect(window.location.hash).toBe('#home');
  expect(fixture.request).toHaveBeenCalledTimes(1);
  expect(fixture.request).toHaveBeenCalledWith(monday);
});

it('시간이_다르면_양쪽을_구분하고_수동_갱신에서_외부_일정이_없어도_확정_일정을_보존한다', async () => {
  const fixture = mount(() => week({ ...event, linkedTaskId: 1,
    startAt: monday + 'T18:00:00+09:00', endAt: monday + 'T19:00:00+09:00' }));
  const view = await panel();
  await view.findByText('2개 일정');
  expect(view.getAllByText('시간 다름')).toHaveLength(2);
  fixture.request.mockReturnValue(week());
  await userEvent.click(screen.getByRole('button', { name: '일정 목록 새로고침' }));
  await view.findByText('1개 일정');
  expect(view.getByRole('link', { name: /확정 일정 독서 모임/ })).toBeVisible();
  expect(view.queryByText('시간 다름')).toBeNull();
  expect(fixture.request).toHaveBeenCalledTimes(2);
});

it('종일은_윗줄에_모으고_외_건수를_누르면_일별로_열며_종료일은_제외한다', async () => {
  const fixture = mount(() => week(event, holiday, { ...holiday, key: 'g2', title: '가족 생일', busy: true }), []);
  const view = await panel();
  await view.findByText('3개 일정');
  expect(view.getAllByRole('listitem').map(row => row.querySelector('strong')?.textContent))
    .toEqual(['전시 기간', '가족 생일', '독서 모임']);
  expect(view.getByText('시간 비움')).toBeVisible();
  await userEvent.click(view.getByText('주간 보기'));
  expect(view.getAllByText('외 1건')).toHaveLength(2);
  await userEvent.click(view.getAllByText('외 1건')[1]);
  expect(view.getByText('2개 일정')).toBeVisible();
  expect(view.getByText('가족 생일')).toBeVisible();
  await userEvent.click(view.getByRole('button', { name: /10월 28일 수요일, 일정 0개/ }));
  expect(view.getByText('이날은 표시할 일정이 없어요.')).toBeVisible();
  expect(fixture.request).toHaveBeenCalledTimes(1);
});

it('반복_회차를_실제_날짜에_놓고_자정_종료는_다음날에_남기지_않는다', async () => {
  mount(() => week({ ...event, startAt: monday + 'T23:30:00+09:00', endAt: '2026-10-27T00:30:00+09:00' },
    { ...event, key: 'g2', startAt: '2026-10-28T22:00:00+09:00', endAt: '2026-10-29T00:00:00+09:00' }), []);
  const view = await panel();
  await view.findByText('24:00');
  await userEvent.click(view.getByText('주간 보기'));
  expect(view.getAllByText(event.title)).toHaveLength(3);
  expect(view.getByRole('button', { name: /Google 독서 모임, 00:00–00:30/ })).toBeVisible();
  expect(view.getByRole('button', { name: /10월 29일 목요일, 일정 0개/ })).toBeVisible();
});

it('조회_실패를_빈_상태로_단정하지_않고_Google만_재시도한다', async () => {
  const fixture = mount(() => fail(), []);
  const view = await panel();
  const retry = await view.findByRole('button', { name: 'Google 일정 다시 불러오기' });
  expect(view.queryByText('이날은 표시할 일정이 없어요.')).toBeNull();
  expect(view.queryByText('0개 일정')).toBeNull();
  fixture.request.mockReturnValue(week());
  await userEvent.click(retry);
  expect(await view.findByText('이날은 표시할 일정이 없어요.')).toBeVisible();
  expect(fixture.transport.mock.calls.filter(([url]) => url === '/tasks')).toHaveLength(1);
});

it('권한이_철회되어도_기존_확정_일정을_유지하고_연결_경로를_안내한다', async () => {
  mount(() => fail('GOOGLE_CALENDAR_REAUTH_REQUIRED'));
  const view = await panel();
  expect(await view.findByRole('link', { name: 'Google 다시 연결하기' })).toHaveAttribute('href', '/#onboarding/2?mode=manage&returnTo=home');
  expect(view.getByText(task.title)).toBeVisible();
});

it('Task를_못_읽어도_연결된_Google_일정을_숨기지_않는다', async () => {
  mount(() => week({ ...event, linkedTaskId: 1 }), [], true, path => path === '/tasks' ? fail() : undefined);
  const view = await panel();
  expect(await view.findByText(/확정 일정 조회 실패/)).toBeVisible();
  expect(await view.findByRole('group', { name: /Google 독서 모임/ })).toBeVisible();
});

it('미연동이면_요청하지_않고_연결_확인_실패를_미연동으로_간주하지_않는다', async () => {
  let offline = true;
  const fixture = mount(() => week(), [], false, url => offline && url === '/api/calendar/status' ? fail() : undefined);
  const view = await panel();
  await view.findByText(/Google 연결 상태를 확인하지 못했어요/);
  expect(view.queryByText('이날은 표시할 일정이 없어요.')).toBeNull();
  offline = false;
  await userEvent.click(view.getByText('연결 상태 다시 확인'));
  expect(await view.findByText('이날은 표시할 일정이 없어요.')).toBeVisible();
  expect(fixture.request).not.toHaveBeenCalled();
});

it('다음_주로_이동한_뒤_도착한_지난주_응답을_버린다', async () => {
  const pending = pendingResponse();
  const fixture = mount(date => date === monday ? pending.promise :
    fixtureJson({ weekStart: date, items: [{ ...holiday, title: '다음 주 행사', startDate: date, endDateExclusive: '2026-11-03' }] }), []);
  const view = await panel();
  await waitFor(() => expect(fixture.request).toHaveBeenCalledTimes(1));
  await userEvent.click(view.getByRole('button', { name: '다음 주' }));
  await view.findByText('다음 주 행사');
  await act(async () => pending.resolve(week(event)));
  expect(view.queryByText(event.title)).toBeNull();
  expect(view.getByText('다음 주 행사')).toBeVisible();
});

it('연결을_다시_확인하면_같은_주여도_이전_Google_계정_일정을_버린다', async () => {
  const fixture = mount(() => week(event), []);
  const view = await panel();
  await view.findByText(event.title);
  const pending = pendingResponse();
  fixture.request.mockReturnValueOnce(pending.promise);
  await userEvent.click(screen.getByText('연결 상태 새로고침'));
  expect(view.queryByText(event.title)).toBeNull();
  expect(view.queryByText('이날은 표시할 일정이 없어요.')).toBeNull();
  await act(async () => pending.resolve(week(holiday)));
  await view.findByText(holiday.title);
  expect(view.queryByText(event.title)).toBeNull();
  expect(fixture.request).toHaveBeenCalledTimes(2);
});

it.each([
  { weekStart: '2026-11-02', items: [event] },
  { weekStart: monday, items: [event, { ...event, key: 'broken', endAt: event.startAt }] },
  { weekStart: monday, items: [{ ...holiday, endDateExclusive: '2026-02-31' }] },
  { weekStart: monday, items: [event, event] },
])('잘못된_주나_깨진_응답을_빈_일정이나_부분_성공으로_표시하지_않는다_$#', async body => {
  mount(() => fixtureJson(body), []);
  const view = await panel();
  await view.findByText('Google 일정 다시 불러오기');
  expect(view.queryByText(event.title)).toBeNull();
  expect(view.queryByText('이날은 표시할 일정이 없어요.')).toBeNull();
});

it('사용자_전환_즉시_이전_일정을_비우고_늦은_재조회도_무시한다', async () => {
  const pending = pendingResponse();
  let account = 1;
  const fixture = mount(() => week(event), [], true, url => url === '/api/auth/me'
    ? fixtureJson({ id: account, name: '사용자' + account, email: `user${account}@example.com` }) : undefined);
  const view = await panel();
  await view.findByText(event.title);
  fixture.request.mockReturnValueOnce(pending.promise).mockReturnValueOnce(week({ ...event, title: '새 계정 일정' }));
  await userEvent.click(screen.getByRole('button', { name: '일정 목록 새로고침' }));
  await waitFor(() => expect(fixture.request).toHaveBeenCalledTimes(2));
  act(() => {
    account = 2;
    localStorage.setItem(AUTH_STORAGE_KEYS.accessToken, 'second-user');
    window.dispatchEvent(new StorageEvent('storage', { key: AUTH_STORAGE_KEYS.accessToken }));
  });
  expect(screen.queryByText(event.title)).toBeNull();
  await screen.findByText('새 계정 일정');
  expect(screen.getByRole('heading', { name: /사용자2님/ })).toBeVisible();
  await act(async () => pending.resolve(week(event)));
  expect(screen.queryByText(event.title)).toBeNull();
  expect(screen.getByText('새 계정 일정')).toBeVisible();
});

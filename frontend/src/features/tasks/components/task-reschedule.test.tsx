import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { TaskReadApi, currentSync } from '@/features/tasks/api/task-read.api';
import { TaskRescheduleAction } from '@/features/tasks/components/task-reschedule';
import { TaskSyncQuery } from '@/features/tasks/components/task-sync-badge';
import { fixtureRecommendation, fixtureTask } from '@/test/task-api-fixture';

const originalStart = '2099-12-15T19:00:00';
const originalEnd = '2099-12-15T20:00:00';
const newStart = '2099-12-15T19:30';
const newEnd = '2099-12-15T20:30';
const revision = '00000000-0000-4000-8000-000000000020';
const task = { ...fixtureTask(20, 'SCHEDULED', '알고리즘 공부'), scheduledStartAt: originalStart, scheduledEndAt: originalEnd };
const sync = { ...fixtureRecommendation(20, 'SYNCED'), recommendedStartAt: originalStart, recommendedEndAt: originalEnd };

function 화면_준비() {
  const request = vi.fn();
  const api = new TaskReadApi({ authenticatedRequest: request });
  const changed = vi.fn();
  const refresh = vi.fn();
  return { request, api, changed, refresh };
}

describe('확정 일정 시간 변경', () => {
  it('30분_늦추기는_시작과_종료를_같이_옮기고_사용자가_확정할_때만_전송한다', async () => {
    const { request, api, changed, refresh } = 화면_준비();
    request.mockResolvedValue({ outcome: 'CHANGED' });
    render(<TaskRescheduleAction task={task} sync={sync} api={api} onChanged={changed} onRefresh={refresh} />);

    fireEvent.click(screen.getByRole('button', { name: '시간 변경' }));
    const dialog = within(screen.getByRole('dialog', { name: '언제로 옮길까요?' }));
    const confirm = dialog.getByRole('button', { name: '이 시간으로 변경' });
    expect(confirm).toBeDisabled();
    fireEvent.click(dialog.getByRole('button', { name: '30분 늦추기' }));
    expect(dialog.getByLabelText('시작 시간')).toHaveValue('19:30');
    expect(dialog.getByText(/19:30–20:30/)).toBeInTheDocument();
    expect(dialog.getByText(/소요 시간은 그대로/)).toBeInTheDocument();
    expect(request).not.toHaveBeenCalled();

    fireEvent.click(confirm);
    fireEvent.click(confirm);
    await waitFor(() => expect(changed).toHaveBeenCalledTimes(1));
    expect(request).toHaveBeenCalledExactlyOnceWith('/tasks/20/reschedule',
      expect.objectContaining({ method: 'POST', body: JSON.stringify({ startAt: newStart, expectedRevision: null }) }));
  });

  it('다른_일정과_충돌하면_입력값을_유지하고_다른_시간을_고를_수_있다', async () => {
    const { request, api, changed, refresh } = 화면_준비();
    request.mockImplementation(async (path: string) => {
      if (path.endsWith('/reschedule')) throw { code: 'TASK_RESCHEDULE_CONFLICT' };
      return path.endsWith('includeHistory=true') ? [sync] : task;
    });
    render(<TaskRescheduleAction task={task} sync={sync} api={api} onChanged={changed} onRefresh={refresh} />);

    fireEvent.click(screen.getByRole('button', { name: '시간 변경' }));
    fireEvent.click(screen.getByRole('button', { name: '30분 늦추기' }));
    fireEvent.click(screen.getByRole('button', { name: '이 시간으로 변경' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('다른 일정이 있거나');
    await waitFor(() => expect(screen.getByLabelText('시작 시간')).toBeEnabled());
    expect(screen.getByLabelText('시작 시간')).toHaveValue('19:30');
    expect(changed).not.toHaveBeenCalled();
  });

  it('새로_열어도_변경_확인_중에는_취소할_수_없고_확인과_재시도는_별도_요청이다', async () => {
    const { request, api, changed, refresh } = 화면_준비();
    request.mockImplementation(async (path: string) => {
      if (path.endsWith('/check')) return { outcome: 'RETRYABLE' };
      if (path.endsWith('/retry')) return { outcome: 'CHANGED' };
      return [{ ...sync, pendingRescheduleStartAt: newStart, scheduleRevision: revision }];
    });
    render(<TaskSyncQuery task={task} api={api} onRescheduled={changed} onCanceled={vi.fn()} onRefresh={refresh} />);
    fireEvent.click(await screen.findByRole('button', { name: '변경 결과 확인' }));
    expect(screen.queryByRole('button', { name: '일정 취소' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '같은 시간으로 다시 시도' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '변경 결과 다시 확인' }));
    const retry = await screen.findByRole('button', { name: '같은 시간으로 다시 시도' });
    expect(request).toHaveBeenLastCalledWith(`/tasks/20/reschedule/${revision}/check`, { method: 'POST' });
    fireEvent.click(retry);
    await waitFor(() => expect(changed).toHaveBeenCalledTimes(1));
    expect(request).toHaveBeenLastCalledWith(`/tasks/20/reschedule/${revision}/retry`, { method: 'POST' });
  });

  it('기존_시간을_유지하면_확정_시간을_바꾸지_않고_미확인_요청을_정리한다', async () => {
    const { request, api, changed, refresh } = 화면_준비();
    request.mockImplementation(async (path: string) => {
      return { outcome: path.endsWith('/check') ? 'RETRYABLE' : 'UNCHANGED' };
    });
    const pending = { ...sync, pendingRescheduleStartAt: newStart, scheduleRevision: revision };
    render(<TaskRescheduleAction task={task} sync={pending} api={api} onChanged={changed} onRefresh={refresh} />);
    fireEvent.click(screen.getByRole('button', { name: '변경 결과 확인' }));
    fireEvent.click(screen.getByRole('button', { name: '변경 결과 다시 확인' }));
    fireEvent.click(await screen.findByRole('button', { name: '기존 시간 유지' }));
    expect(await screen.findByText(/기존 시간이 유지됐어요/)).toBeInTheDocument();
    expect(request).toHaveBeenLastCalledWith(`/tasks/20/reschedule/${revision}/keep`, { method: 'POST' });
    expect(changed).not.toHaveBeenCalled();
  });

  it('응답이_유실되어도_서버가_이미_변경한_시간을_확인하면_다시_전송하지_않는다', async () => {
    const { request, api, changed, refresh } = 화면_준비();
    const moved = { ...task, scheduledStartAt: newStart, scheduledEndAt: newEnd };
    const record = { ...sync, rescheduledStartAt: newStart, rescheduledEndAt: newEnd, scheduleRevision: revision };
    request.mockImplementation(async (path: string) => {
      if (path.endsWith('/reschedule')) throw new Error('Simulated network failure');
      return path.endsWith('includeHistory=true') ? [record] : moved;
    });
    render(<TaskRescheduleAction task={task} sync={sync} api={api} onChanged={changed} onRefresh={refresh} />);
    fireEvent.click(screen.getByRole('button', { name: '시간 변경' }));
    fireEvent.click(screen.getByRole('button', { name: '30분 늦추기' }));
    fireEvent.click(screen.getByRole('button', { name: '이 시간으로 변경' }));

    await waitFor(() => expect(changed).toHaveBeenCalledTimes(1));
    expect(request.mock.calls.filter(([path]) => path === '/tasks/20/reschedule')).toHaveLength(1);
    expect(currentSync(moved, [record])).toBe(record);
    expect(currentSync(moved, [sync])).toBeNull();
  });
});

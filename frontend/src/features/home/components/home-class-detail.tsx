import { useCallback } from 'react';
import { displayTime } from '@/features/timetable/api/timetable.api';
import type { TimetableApi } from '@/features/timetable/api/timetable.api';
import { TimetableDialog } from '@/features/timetable/components/timetable-dialog';
import { DAY_LABELS, TIMETABLE_DAYS } from '@/features/timetable/timetable.types';
import { useRemoteRead } from '@/shared/hooks/use-remote-read';
import { RemoteReadNotice } from '@/shared/components/remote-read-notice';

export function HomeClassDetail({ api, id, onClose }: { api: TimetableApi; id: number; onClose: () => void }) {
  const request = useCallback(() => api.read(id), [api, id]); const detail = useRemoteRead(request);
  const slot = detail.data;
  return <TimetableDialog title={slot?.subjectName || '수업 상세'} busy={false} onClose={onClose} fallbackFocus={() => document.getElementById('main')?.focus()}>
    <RemoteReadNotice {...detail} label="수업 상세를" onRetry={detail.refresh} />
    {slot && <dl className="condition-grid"><div><dt>요일</dt><dd>{DAY_LABELS[TIMETABLE_DAYS.find((day) => day === slot.dayOfWeek)!]}요일</dd></div>
      <div><dt>시간</dt><dd>{displayTime(slot.startTime)}–{displayTime(slot.endTime)}</dd></div><div className="full"><dt>장소</dt><dd>{slot.location || '장소 미등록'}</dd></div></dl>}
    <div className="actions"><button type="button" className="btn btn-secondary" onClick={onClose}>닫기</button><a className="btn btn-primary" href="/#timetable">시간표 관리하기</a></div>
  </TimetableDialog>;
}

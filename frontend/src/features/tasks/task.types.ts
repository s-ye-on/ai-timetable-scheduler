import type { SettingsClient } from '@/features/preferences/preference.types';
export type TaskReadClient = SettingsClient;
export const TASK_STATUSES = ['UNSCHEDULED', 'SCHEDULED', 'COMPLETED', 'CANCELED'] as const;
export const RECOMMENDATION_STATUSES = ['PROPOSED', 'SELECTED', 'REJECTED', 'EXPIRED', 'SYNCED', 'SYNC_FAILED', 'CANCEL_PENDING', 'CANCELED'] as const;
export const TASK_DAY_LABELS = {
  MONDAY: '월', TUESDAY: '화', WEDNESDAY: '수', THURSDAY: '목', FRIDAY: '금', SATURDAY: '토', SUNDAY: '일',
} as const;
export type TaskDay = keyof typeof TASK_DAY_LABELS;
export const TASK_DAYS = Object.keys(TASK_DAY_LABELS) as TaskDay[];
export interface TaskRead {
  id: number; title: string; category: 'STUDY' | 'ASSIGNMENT' | 'APPOINTMENT' | 'PERSONAL'; durationMinutes: number;
  preferredDate: string | null; preferredDayOfWeek: TaskDay | null; preferredStartDate: string | null; preferredEndDate: string | null;
  excludedDaysOfWeek: readonly TaskDay[];
  excludedDates: readonly string[];
  preferredTimeRange: string | null; deadline: string | null; priority: 'HIGH' | 'NORMAL' | 'LOW'; description: string | null;
  dateRequired: boolean | null; timeRequired: boolean | null; preferredStartTime: string | null;
  scheduledStartAt: string | null; scheduledEndAt: string | null; status: typeof TASK_STATUSES[number];
}
export interface RecommendationRead {
  id: number; taskId: number; recommendedStartAt: string; recommendedEndAt: string; rank: number; score: number;
  fitScore?: number | null;
  rescheduledStartAt?: string | null;
  rescheduledEndAt?: string | null;
  pendingRescheduleStartAt?: string | null;
  scheduleRevision?: string | null;
  reason: string | null; status: typeof RECOMMENDATION_STATUSES[number]; syncRetryable: boolean;
  matchType: 'EXACT' | 'TIME_CHANGED' | 'DATE_CHANGED' | 'DATE_AND_TIME_CHANGED' | 'GENERAL' | null;
}

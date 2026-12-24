import type { Client } from './api';

export interface LeaveBalance {
  leaveType: string;
  allowance: number;
  approved: number;
  pending: number;
  remaining: number;
}

export interface LeaveRow {
  id: string;
  leaveType: string;
  fromDate: string;
  toDate: string;
  days: number;
  status: string;
  halfDay: string | null;
  waitingFor: string | null;
  decisionNote: string | null;
}

export interface LeaveSummary {
  yearId: string;
  balances: LeaveBalance[];
  requests: LeaveRow[];
}

export const LEAVE_TYPES = ['CASUAL', 'SICK', 'EARNED', 'UNPAID'] as const;
export const leaveTypeName = (t: string) => t.charAt(0) + t.slice(1).toLowerCase();

/** The caller's balance and own requests for the campus's current year; null when the campus has no current year. */
export async function loadLeave(
  client: Pick<Client, 'request'>,
  campusId: string,
): Promise<LeaveSummary | null> {
  const s = await client.request<{ year: { id: string } | null }>(
    `/api/v1/campuses/${campusId}/academic-structure`,
  );
  if (!s.year) return null;
  const [balances, requests] = await Promise.all([
    client.request<LeaveBalance[]>(`/api/v1/academic-years/${s.year.id}/leave-balance`),
    client.request<LeaveRow[]>(`/api/v1/academic-years/${s.year.id}/leave-requests`),
  ]);
  return { yearId: s.year.id, balances, requests };
}

const DAY = /^\d{4}-\d{2}-\d{2}$/;

/** What is wrong with the dates before sending; null when fine. */
export function leaveProblem(from: string, to: string, half: boolean): string | null {
  if (!DAY.test(from) || !DAY.test(to)) return 'Write dates as year-month-day, for example 2026-12-28.';
  if (to < from) return 'The last day cannot be before the first day.';
  if (half && from !== to) return 'A half day is for one date. Use the same first and last day.';
  return null;
}

export const requestLeave = (
  client: Pick<Client, 'request'>,
  yearId: string,
  v: { leaveType: string; fromDate: string; toDate: string; reason: string; half: boolean },
) =>
  client.request(`/api/v1/academic-years/${yearId}/leave-requests`, {
    method: 'POST',
    json: {
      leaveType: v.leaveType,
      fromDate: v.fromDate,
      toDate: v.toDate,
      ...(v.reason.trim() ? { reason: v.reason.trim() } : {}),
      ...(v.half ? { halfDay: 'FIRST' } : {}),
    },
  });

export const cancelLeave = (client: Pick<Client, 'request'>, id: string) =>
  client.request(`/api/v1/leave-requests/${id}/decision`, { method: 'POST', json: { decision: 'CANCEL' } });

export function leaveLine(r: LeaveRow): string {
  const span = r.fromDate === r.toDate ? r.fromDate : `${r.fromDate} to ${r.toDate}`;
  const size = r.halfDay ? 'half day' : `${r.days} day${r.days === 1 ? '' : 's'}`;
  const state =
    r.status === 'PENDING' && r.waitingFor ? `waiting for ${r.waitingFor}` : r.status.toLowerCase();
  return `${leaveTypeName(r.leaveType)}, ${span}, ${size}, ${state}`;
}

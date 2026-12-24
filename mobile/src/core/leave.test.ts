/* eslint-disable @typescript-eslint/no-explicit-any */
import { describe, expect, it, vi } from 'vitest';
import { cancelLeave, leaveLine, leaveProblem, loadLeave, requestLeave } from './leave';

describe('leave on the phone', () => {
  it('loads balance and own requests for the current year, and nothing without a year', async () => {
    const request = vi.fn(async (p: string): Promise<any> => {
      if (p.endsWith('/academic-structure')) return { year: { id: 'y1' } };
      if (p.endsWith('/leave-balance'))
        return [{ leaveType: 'CASUAL', allowance: 12, approved: 2, pending: 1, remaining: 9 }];
      return [];
    });
    const s = await loadLeave({ request } as never, 'c1');
    expect(s?.yearId).toBe('y1');
    expect(s?.balances[0]!.remaining).toBe(9);
    expect(await loadLeave({ request: async () => ({ year: null }) } as never, 'c1')).toBeNull();
  });

  it('checks dates before sending', () => {
    expect(leaveProblem('28-12-2026', '2026-12-29', false)).toMatch(/year-month-day/);
    expect(leaveProblem('2026-12-29', '2026-12-28', false)).toMatch(/cannot be before/);
    expect(leaveProblem('2026-12-28', '2026-12-29', true)).toMatch(/half day/);
    expect(leaveProblem('2026-12-28', '2026-12-29', false)).toBeNull();
  });

  it('sends a request and a cancel', async () => {
    const request = vi.fn(async (): Promise<any> => ({}));
    await requestLeave({ request } as never, 'y1', {
      leaveType: 'SICK',
      fromDate: '2026-12-28',
      toDate: '2026-12-28',
      reason: ' fever ',
      half: true,
    });
    expect(request).toHaveBeenCalledWith('/api/v1/academic-years/y1/leave-requests', {
      method: 'POST',
      json: {
        leaveType: 'SICK',
        fromDate: '2026-12-28',
        toDate: '2026-12-28',
        reason: 'fever',
        halfDay: 'FIRST',
      },
    });
    await cancelLeave({ request } as never, 'l1');
    expect(request).toHaveBeenLastCalledWith('/api/v1/leave-requests/l1/decision', {
      method: 'POST',
      json: { decision: 'CANCEL' },
    });
  });

  it('words a request', () => {
    const r = {
      id: 'l',
      leaveType: 'CASUAL',
      fromDate: '2026-12-28',
      toDate: '2026-12-30',
      days: 3,
      status: 'PENDING',
      halfDay: null,
      waitingFor: 'Principal',
      decisionNote: null,
    };
    expect(leaveLine(r)).toBe('Casual, 2026-12-28 to 2026-12-30, 3 days, waiting for Principal');
    expect(
      leaveLine({ ...r, toDate: r.fromDate, halfDay: 'FIRST', status: 'APPROVED', waitingFor: null }),
    ).toBe('Casual, 2026-12-28, half day, approved');
  });
});

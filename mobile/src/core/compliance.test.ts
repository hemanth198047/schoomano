/* eslint-disable @typescript-eslint/no-explicit-any */
import { describe, expect, it, vi } from 'vitest';
import { dueLine, evidenceProblem, loadDue, recordDone, todayIst } from './compliance';

const item = (id: string, standing: string, nextDueOn: string | null) => ({
  id,
  title: id,
  category: 'FIRE_SAFETY',
  ownerName: 'Asha',
  nextDueOn,
  standing,
});

describe('compliance on the phone', () => {
  it('lists overdue items first, then those due soon by date, and skips the rest and campuses that refuse', async () => {
    const request = vi.fn(async (path: string): Promise<any> => {
      if (path.includes('/c1/'))
        return [
          item('a', 'DUE_SOON', '2026-12-30'),
          item('b', 'CURRENT', '2027-06-01'),
          item('c', 'OVERDUE', '2026-12-01'),
        ];
      if (path.includes('/c2/')) return [item('d', 'DUE_SOON', '2026-12-26'), item('e', 'RETIRED', null)];
      throw new Error('403');
    });
    const rows = await loadDue({ request } as never, [
      { id: 'c1', name: 'North' },
      { id: 'c2', name: 'South' },
      { id: 'c3', name: 'Off' },
    ]);
    expect(rows.map((r) => r.id)).toEqual(['c', 'd', 'a']);
    expect(rows[1]!.campusName).toBe('South');
  });

  it('words the due date', () => {
    expect(dueLine({ ...item('x', 'OVERDUE', '2026-12-01'), campusId: '', campusName: '' } as never)).toBe(
      'Overdue since 2026-12-01',
    );
    expect(dueLine({ ...item('x', 'DUE_SOON', '2026-12-30'), campusId: '', campusName: '' } as never)).toBe(
      'Due 2026-12-30',
    );
  });

  it('checks the reference and sends it only when given', async () => {
    expect(evidenceProblem('')).toBeNull();
    expect(evidenceProblem('a')).not.toBeNull();
    expect(evidenceProblem('x'.repeat(201))).not.toBeNull();
    const request = vi.fn().mockResolvedValue({});
    await recordDone({ request }, 'i1', '2026-12-24', ' Certificate 12 ');
    expect(request).toHaveBeenCalledWith('/api/v1/compliance-items/i1/evidence', {
      method: 'POST',
      json: { doneOn: '2026-12-24', reference: 'Certificate 12' },
    });
    await recordDone({ request }, 'i1', '2026-12-24', '');
    expect(request).toHaveBeenLastCalledWith('/api/v1/compliance-items/i1/evidence', {
      method: 'POST',
      json: { doneOn: '2026-12-24' },
    });
  });

  it('uses the date in India', () => {
    expect(todayIst(new Date('2026-12-23T20:00:00Z'))).toBe('2026-12-24');
    expect(todayIst(new Date('2026-12-24T10:00:00Z'))).toBe('2026-12-24');
  });
});

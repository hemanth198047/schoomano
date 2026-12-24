/* eslint-disable @typescript-eslint/no-explicit-any */
import { describe, expect, it, vi } from 'vitest';
import { feeLine, lastWeek, loadFigures, percentText, type CampusFigures } from './figures';

describe('figures on the phone', () => {
  it('asks for the last seven days in India', () => {
    expect(lastWeek(new Date('2026-12-23T20:00:00Z'))).toEqual({ from: '2026-12-18', to: '2026-12-24' });
  });

  it('collects figures per campus and leaves out campuses without a year or that refuse', async () => {
    const request = vi.fn(async (path: string): Promise<any> => {
      if (path.endsWith('/c1/academic-structure')) return { year: { id: 'y1' } };
      if (path.endsWith('/c2/academic-structure')) return { year: null };
      if (path.endsWith('/c3/academic-structure')) throw new Error('403');
      return {
        yearLabel: '2026-27',
        enrolment: { enrolled: 420 },
        attendance: {
          marks: 900,
          percent: 93.4,
          sections: [
            { section: '5-A', percent: 88 },
            { section: '6-B', percent: null },
            { section: '7-A', percent: 90 },
            { section: '8-A', percent: 91 },
            { section: '9-A', percent: 92 },
          ],
        },
        fees: { overdueInvoices: 2, overduePaise: 500000, outstandingPaise: 1500000 },
      };
    });
    const rows = await loadFigures(
      { request },
      [
        { id: 'c1', name: 'North' },
        { id: 'c2', name: 'South' },
        { id: 'c3', name: 'Off' },
      ],
      new Date('2026-12-24T05:00:00Z'),
    );
    expect(rows).toHaveLength(1);
    expect(rows[0]!.lowestClasses.map((x) => x.section)).toEqual(['5-A', '7-A', '8-A']);
    expect(request).toHaveBeenCalledWith('/api/v1/academic-years/y1/analytics?from=2026-12-18&to=2026-12-24');
  });

  it('words the numbers', () => {
    expect(percentText(null)).toBe('no data');
    expect(percentText(93.44)).toBe('93.4%');
    const f = { overdueInvoices: 0, overduePaise: 0, outstandingPaise: 250000 } as CampusFigures;
    expect(feeLine(f)).toBe('No overdue fees. ₹2,500.00 outstanding.');
    expect(feeLine({ ...f, overdueInvoices: 1, overduePaise: 100000 })).toBe(
      '1 overdue invoice, ₹1,000.00. ₹2,500.00 outstanding in all.',
    );
  });
});

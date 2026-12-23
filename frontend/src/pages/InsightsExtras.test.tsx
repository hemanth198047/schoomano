import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { InsightsExtras, csvCell } from './InsightsExtras';

describe('InsightsExtras', () => {
  it('quotes csv cells and defuses formulas', () => {
    expect(csvCell('5-A')).toBe('"5-A"');
    expect(csvCell('=SUM(A1)')).toBe('"\'=SUM(A1)"');
    expect(csvCell('say "hi"')).toBe('"say ""hi"""');
    expect(csvCell(-3)).toBe('"-3"');
    expect(csvCell(null)).toBe('""');
  });

  it('shows alerts, assessments, trend and campus comparison, and saves a view and a limit', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/analytics/assessments'))
        return {
          body: {
            yearId: 'y',
            classes: [{ section: 'Grade 6 A', children: 8, averagePercent: 71.5 }],
            hiddenSmallClasses: 1,
            subjects: [{ subject: 'Science', marks: 8, averagePercent: 64 }],
            terms: [{ term: 'Term 1', marks: 16, averagePercent: 68 }],
          },
        };
      if (url.endsWith('/analytics/trend'))
        return {
          body: [
            { month: '2026-10', marks: 100, attended: 90, percent: 90 },
            { month: '2026-11', marks: 100, attended: 80, percent: 80 },
          ],
        };
      if (url.endsWith('/analytics/campuses'))
        return {
          body: [
            { campusId: 'a', campus: 'North', enrolled: 40, attendancePercent: 91, feesCollectedPercent: 70 },
            {
              campusId: 'b',
              campus: 'South',
              enrolled: 30,
              attendancePercent: 85,
              feesCollectedPercent: null,
            },
          ],
        };
      if (url.endsWith('/analytics/alerts'))
        return {
          body: [
            {
              metric: 'ATTENDANCE_PERCENT',
              what: 'Grade 6 A attendance, last 30 days',
              actualPercent: 82,
              minPercent: 90,
            },
          ],
        };
      if (url.endsWith('/analytics/saved-reports') && init.method === 'POST')
        return { status: 201, body: { id: 'r1', name: 'Month', rangeDays: 30 } };
      if (url.endsWith('/analytics/saved-reports'))
        return { body: [{ id: 'r0', name: 'Week', rangeDays: 7 }] };
      if (url.includes('/analytics/thresholds/') && init.method === 'PUT')
        return { body: { metric: 'x', minPercent: 90 } };
      if (url.endsWith('/analytics/thresholds')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    let picked = 0;
    const { container } = renderWithApp(
      <InsightsExtras yearId="y" campusId="c" days={30} onUseRange={(n) => (picked = n)} />,
    );
    expect(await screen.findByText(/Grade 6 A attendance, last 30 days/)).toBeInTheDocument();
    expect(await screen.findByText(/Grade 6 A: 71.5%/)).toBeInTheDocument();
    expect(screen.getByText(/1 classes with fewer than five children/)).toBeInTheDocument();
    expect(screen.getByText(/2026-11: 80%/)).toBeInTheDocument();
    expect(screen.getByRole('table', { name: /Last 30 days of attendance/ })).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);

    await userEvent.click(await screen.findByRole('button', { name: 'Open Week' }));
    expect(picked).toBe(7);
    await userEvent.type(screen.getByLabelText(/^Name for this view/), 'Month');
    await userEvent.click(screen.getByRole('button', { name: 'Save this view' }));
    const post = calls.find((c) => c.init.method === 'POST')!;
    expect(JSON.parse(String(post.init.body))).toEqual({ name: 'Month', rangeDays: 30 });

    await userEvent.type(screen.getByLabelText('Fees collected, lowest percent'), '90');
    await userEvent.click(screen.getByRole('button', { name: 'Save limit for Fees collected' }));
    const put = calls.find((c) => c.init.method === 'PUT')!;
    expect(put.url).toContain('/thresholds/FEES_COLLECTED_PERCENT');
    expect(JSON.parse(String(put.init.body))).toEqual({ minPercent: 90 });
  });
});

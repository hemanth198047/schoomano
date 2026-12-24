import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { daysLine, StandingPasses } from './StandingPasses';

const pass = {
  id: 'p1',
  visitorName: 'Vendor Rao',
  organisation: null,
  purpose: 'Weekly delivery',
  weekdays: [2, 4],
  validFrom: '2026-12-01',
  validUntil: '2026-12-31',
  host: 'Asha Staff',
  status: 'ACTIVE',
};

describe('StandingPasses', () => {
  it('names the days', () => {
    expect(daysLine([4, 2])).toBe('Tue, Thu');
  });
  it('lets the gate check a due guest in', async () => {
    const calls: string[] = [];
    stubFetch((url, init) => {
      if (init?.method === 'POST') {
        calls.push(url);
        return { body: { visitId: 'v1' } };
      }
      return { body: [pass] };
    });
    renderWithApp(<StandingPasses campusId="c1" canRecord canVouch={false} onChanged={() => {}} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Check in Vendor Rao' }));
    expect(calls.some((u) => u.endsWith('/standing-passes/p1/arrive'))).toBe(true);
  });
  it('lets staff end their own pass', async () => {
    const calls: string[] = [];
    stubFetch((url, init) => {
      if (init?.method === 'POST') {
        calls.push(url);
        return { body: pass };
      }
      return { body: [pass] };
    });
    renderWithApp(<StandingPasses campusId="c1" canRecord={false} canVouch onChanged={() => {}} />);
    await userEvent.click(await screen.findByRole('button', { name: 'End pass for Vendor Rao' }));
    expect(calls.some((u) => u.endsWith('/standing-passes/p1/end'))).toBe(true);
  });
});

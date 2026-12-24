import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { TripReport } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { TripReportPanel, tripReportCsv } from './TripReportPanel';

const report: TripReport = {
  trips: [
    {
      tripId: 't1',
      name: 'Museum, "science" wing',
      destination: 'Bengaluru',
      tripDate: '2026-12-10',
      status: 'COMPLETED',
      costPaise: 25000,
      invited: 10,
      given: 7,
      declined: 1,
      noAnswer: 2,
      departed: 7,
      returned: 7,
      notReturned: 0,
      consentPercent: 70,
    },
    {
      tripId: 't2',
      name: 'Fort walk',
      destination: 'Hampi',
      tripDate: '2026-12-20',
      status: 'PLANNED',
      costPaise: 0,
      invited: 0,
      given: 0,
      declined: 0,
      noAnswer: 0,
      departed: 0,
      returned: 0,
      notReturned: 0,
      consentPercent: null,
    },
  ],
  totals: { trips: 2, invited: 10, given: 7, declined: 1, noAnswer: 2, notReturned: 0 },
};

afterEach(() => vi.restoreAllMocks());

describe('trip report', () => {
  it('writes a CSV with a header, quoted cells and an empty consent for a trip with nobody invited', () => {
    const lines = tripReportCsv(report).split('\r\n');
    expect(lines).toHaveLength(3);
    expect(lines[0]).toContain('Consent %');
    expect(lines[1]).toContain('"Museum, ""science"" wing"');
    expect(lines[2]?.endsWith(',""')).toBe(true);
  });

  it('shows the table, totals and a download that frees the temporary link', async () => {
    stubFetch(() => ({ body: report }));
    const create = vi.fn(() => 'blob:x');
    const revoke = vi.fn();
    Object.assign(URL, { createObjectURL: create, revokeObjectURL: revoke });
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const { container } = renderWithApp(<TripReportPanel yearId="y1" />);
    expect(await screen.findByText(/2 trips, 10 places, 7 said yes/)).toBeInTheDocument();
    expect(screen.getByText('none invited')).toBeInTheDocument();
    expect(screen.getByText('70%')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(screen.getByRole('button', { name: 'Download the trip report' }));
    expect(create).toHaveBeenCalledOnce();
    expect(click).toHaveBeenCalledOnce();
    expect(revoke).toHaveBeenCalledWith('blob:x');
  });

  it('shows nothing when there are no trips or the call fails', async () => {
    stubFetch(() => ({ body: { trips: [], totals: report.totals } }));
    const first = renderWithApp(<TripReportPanel yearId="y1" />);
    await new Promise((r) => setTimeout(r, 20));
    expect(first.container.querySelector('section')).toBeNull();
    first.unmount();
    stubFetch(() => ({ status: 500, body: { code: 'x' } }));
    const second = renderWithApp(<TripReportPanel yearId="y1" />);
    await new Promise((r) => setTimeout(r, 20));
    expect(second.container.querySelector('section')).toBeNull();
  });
});

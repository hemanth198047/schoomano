import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { CertificateButton } from './CertificateButton';
import { OperationsHealthPanel } from './OperationsHealthPanel';
import { TripReportPanel, tripReportCsv } from './TripReportPanel';
import { VisitorGroup } from './VisitorGroup';

describe('VisitorGroup', () => {
  it('sends one guest per line and offers to remind hosts of long stays', async () => {
    const calls = stubFetch((url) => {
      if (url.endsWith('/visit-hosts'))
        return { body: [{ personId: 'h1', name: 'Ravi', designation: 'Teacher' }] };
      if (url.includes('/long-stay'))
        return {
          body: [
            {
              id: 'v1',
              visitorName: 'Old Guest',
              host: 'Ravi',
              checkedInAt: '2026-12-23T04:00:00Z',
              minutesInside: 250,
            },
          ],
        };
      if (url.includes('/remind-hosts')) return { body: { hosts: 1, visitors: 1 } };
      return { status: 201, body: { checkedIn: 2, visitIds: [] } };
    });
    const { container } = renderWithApp(<VisitorGroup campusId="c1" onChanged={() => undefined} />);
    expect(await screen.findByText('Old Guest')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    const save = screen.getByRole('button', { name: 'Check the group in' });
    expect(save).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/^Group members/), 'Ann One{enter}Bo Two');
    await userEvent.type(screen.getByLabelText('Group purpose'), 'Annual audit');
    await userEvent.click(save);
    const post = calls.find((c) => c.url.endsWith('/visits/group'))!;
    expect(JSON.parse(String(post.init.body)).guests).toEqual([{ name: 'Ann One' }, { name: 'Bo Two' }]);
    await userEvent.click(screen.getByRole('button', { name: 'Remind their hosts' }));
    expect(await screen.findByText('Reminded 1 hosts about 1 visitors.')).toBeInTheDocument();
  });
});

describe('TripReportPanel', () => {
  const report = {
    trips: [
      {
        tripId: 't1',
        name: 'Museum',
        destination: 'City',
        tripDate: '2026-12-20',
        status: 'COMPLETED',
        costPaise: 50000,
        invited: 4,
        given: 3,
        declined: 1,
        noAnswer: 0,
        departed: 3,
        returned: 2,
        notReturned: 1,
        consentPercent: 75,
      },
    ],
    totals: { trips: 1, invited: 4, given: 3, declined: 1, noAnswer: 0, notReturned: 1 },
  };
  it('shows a table and builds a CSV', async () => {
    stubFetch(() => ({ body: report }));
    const { container } = renderWithApp(<TripReportPanel yearId="y1" />);
    expect(await screen.findByText('Museum')).toBeInTheDocument();
    expect(screen.getByText('2 of 3')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    expect(tripReportCsv(report)).toContain(
      '"Museum","City","2026-12-20","COMPLETED","50000","4","3","1","0","3","2","1","75"',
    );
  });
});

describe('CertificateButton', () => {
  it('opens the certificate with its serial', async () => {
    stubFetch(() => ({
      body: {
        achievementId: 'a1',
        studentName: 'Anaya Rao',
        activityName: 'Quiz club',
        title: 'Winner',
        level: 'DISTRICT',
        achievedOn: '2026-12-01',
        note: null,
        campusName: 'North Campus',
        leadName: 'Mrs Das',
        serial: 'ACH-ABCD1234',
      },
    }));
    renderWithApp(<CertificateButton achievementId="a1" label="Winner for Anaya" />);
    await userEvent.click(screen.getByRole('button', { name: 'Certificate for Winner for Anaya' }));
    expect(await screen.findByText('Anaya Rao')).toBeInTheDocument();
    expect(screen.getByText(/ACH-ABCD1234/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Print the certificate' })).toBeInTheDocument();
  });
});

describe('OperationsHealthPanel', () => {
  it('states the overall level and each count', async () => {
    stubFetch(() => ({
      body: {
        overall: 'ACTION',
        signals: [
          { key: 'events_stuck', label: 'Events waiting', count: 2, level: 'ACTION' },
          { key: 'keys_expiring', label: 'Keys expiring', count: 0, level: 'OK' },
        ],
      },
    }));
    const { container } = renderWithApp(<OperationsHealthPanel />);
    expect(await screen.findByText('Stuck', { selector: 'strong' })).toBeInTheDocument();
    expect(screen.getByText(/Events waiting/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });
});

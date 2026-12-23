import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { StaffMember } from '../api/types';
import { renderWithApp, stubFetch } from '../test/render';
import { StaffRecord } from './StaffRecord';

const staff: StaffMember[] = [
  {
    personId: 'p1',
    name: 'Ravi Teacher',
    employeeNo: 'E1',
    designation: 'Teacher',
    department: null,
    employmentType: 'FULL_TIME',
    joinedOn: '2020-04-01',
    status: 'ACTIVE',
    leftOn: null,
  },
];

describe('StaffRecord', () => {
  it('records a contract and walks a leaving through its clearances', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/contracts') && init.method === 'POST') return { status: 201, body: [] };
      if (url.endsWith('/contracts'))
        return {
          body: [
            {
              id: 'c1',
              kind: 'PROBATION',
              startsOn: '2024-04-01',
              endsOn: '2024-09-30',
              notes: null,
              status: 'RUNNING',
              closedOn: null,
            },
          ],
        };
      if (url.endsWith('/exit'))
        return {
          body: {
            id: 'x1',
            personId: 'p1',
            lastDay: '2026-12-31',
            reason: 'Moving',
            status: 'OPEN',
            done: [{ item: 'HAND_OVER', doneBy: 'Asha', doneAt: '2026-12-20T00:00:00Z', note: null }],
            remaining: ['ASSETS_RETURNED'],
          },
        };
      return { body: {} };
    });
    const user = userEvent.setup();
    renderWithApp(<StaffRecord campusId="c" staff={staff} />);
    await user.selectOptions(screen.getByLabelText('Staff member'), 'p1');
    expect(await screen.findByText(/Probation, from/)).toBeInTheDocument();
    await user.type(screen.getByLabelText('Contract starts'), '2024-10-01');
    await user.click(screen.getByRole('button', { name: 'Record contract' }));
    const post = calls.find((c) => c.url.endsWith('/contracts') && c.init.method === 'POST');
    expect(JSON.parse(String(post?.init.body))).toMatchObject({ kind: 'PERMANENT', startsOn: '2024-10-01' });
    expect(await screen.findByText(/Leaving on/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Complete leaving' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: 'Mark assets returned' }));
    expect(calls.some((c) => c.url.endsWith('/staff-exits/x1/clear'))).toBe(true);
  });
});

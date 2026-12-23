import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { ActivityReport } from './ActivityReport';

describe('ActivityReport', () => {
  it('shows each activity with its attendance and the members who need a look', async () => {
    stubFetch((url) => {
      if (url.endsWith('/activities/report'))
        return {
          body: [
            {
              id: 'a1',
              name: 'Chess Club',
              kind: 'CLUB',
              status: 'OPEN',
              members: 12,
              waiting: 2,
              sessions: 8,
              attendancePercent: 72,
              achievements: 3,
              lowAttendance: 2,
            },
            {
              id: 'a2',
              name: 'Drama',
              kind: 'ARTS',
              status: 'OPEN',
              members: 5,
              waiting: 0,
              sessions: 0,
              attendancePercent: null,
              achievements: 0,
              lowAttendance: 0,
            },
          ],
        };
      if (url.endsWith('/a1/participation'))
        return {
          body: [
            {
              studentId: 's1',
              name: 'Anaya Rao',
              joinedOn: '2026-06-20',
              sessions: 8,
              attended: 3,
              percent: 38,
            },
          ],
        };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(<ActivityReport yearId="y" />);
    expect(await screen.findByText('72%')).toBeInTheDocument();
    expect(screen.getByText('No sessions marked')).toBeInTheDocument();
    expect(screen.getByText('2 below 60%')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Members of Chess Club' }));
    expect(await screen.findByText(/3 of 8 sessions \(38%\)/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });
});

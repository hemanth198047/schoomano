import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import {
  ActivitiesPage,
  canManageActivities,
  canSeeActivities,
  canTakeActivityAttendance,
} from './ActivitiesPage';

const person = (roleKey: string): Me => ({
  personId: 'p1',
  displayName: 'Someone',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [{ roleKey, scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' }],
  children: [],
  policyVersion: 'test',
});
const campuses: Campus[] = [
  { id: 'n', code: 'N', name: 'North Campus', timeZone: 'Asia/Kolkata', status: 'ACTIVE', legalEntity: 'X' },
];
const structure = {
  campusId: 'n',
  campusName: 'North',
  years: [],
  year: { id: 'y1', label: '2026-27', startsOn: '2026-04-01', endsOn: '2027-03-31', status: 'ACTIVE' },
  calendar: [],
  programmes: [],
};
const chess = {
  id: 'a1',
  name: 'Chess Club',
  kind: 'CLUB',
  capacity: 10,
  leadName: 'Mr Rao',
  status: 'OPEN',
  members: 1,
  sessions: 1,
};

describe('ActivitiesPage', () => {
  it('knows who does what', () => {
    expect(canManageActivities(person('campus_admin'))).toBe(true);
    expect(canManageActivities(person('teacher'))).toBe(false);
    expect(canTakeActivityAttendance(person('teacher'))).toBe(true);
    expect(canSeeActivities(person('transport_attendant'))).toBe(false);
  });

  it('shows the house table and lets staff award points', async () => {
    let standings = [
      { houseId: 'h1', name: 'Ruby', colour: null, points: 4, rank: 1 },
      { houseId: 'h2', name: 'Sapphire', colour: null, points: 0, rank: 2 },
    ];
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/house-standings')) return { body: standings };
      if (url.includes('/house-points') && init.method === 'POST') {
        standings = [{ ...standings[0]!, points: 9 }, standings[1]!];
        return { status: 201, body: { id: 'x' } };
      }
      if (url.includes('/house-points')) return { body: [] };
      if (url.endsWith('/houses')) return { body: [] };
      if (url.includes('/students?')) {
        return {
          body: {
            students: [
              { id: 's1', displayName: 'Anaya Rao', status: 'ENROLLED', guardians: 1, schoolRef: 'A1' },
            ],
          },
        };
      }
      if (url.endsWith('/activities')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <ActivitiesPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />,
    );
    const table = await screen.findByRole('list', { name: 'House table' });
    expect(table).toHaveTextContent('Ruby');
    expect(table).toHaveTextContent('4 points');
    expect(await axeViolations(container)).toEqual([]);
    const form = screen.getByRole('form', { name: 'Award house points' });
    await user.type(within(form).getByLabelText('Find a child for points'), 'Anaya');
    await user.click(within(form).getByRole('button', { name: 'Search for child' }));
    await user.click(await within(form).findByRole('button', { name: 'Choose Anaya Rao' }));
    expect(within(form).queryByRole('button', { name: /Put in/ })).not.toBeInTheDocument();
    await user.type(within(form).getByLabelText('Points (negative takes away)'), '5');
    await user.type(within(form).getByLabelText('Reason for the points'), 'Quiz win');
    await user.click(within(form).getByRole('button', { name: 'Record points' }));
    const post = calls.find((c) => c.url.includes('/house-points') && c.init.method === 'POST')!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      academicYearId: 'y1',
      studentId: 's1',
      points: 5,
      reason: 'Quiz win',
    });
    expect(await screen.findByText('9 points')).toBeInTheDocument();
  });

  it('lets the campus office add an activity', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/activities') && init.method === 'POST') return { status: 201, body: chess };
      if (url.endsWith('/activities')) return { body: [chess] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <ActivitiesPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText('Chess Club')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await user.type(screen.getByLabelText('Activity name'), 'Football');
    await user.selectOptions(screen.getByLabelText('Kind'), 'SPORT');
    await user.click(screen.getByRole('button', { name: 'Add activity' }));
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'POST')?.init.body))).toMatchObject({
      name: 'Football',
      kind: 'SPORT',
    });
  });

  it('lets a teacher take attendance without management buttons', async () => {
    const today = new Date(Date.now() + 5.5 * 3600 * 1000).toISOString().slice(0, 10);
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/attendance') && init.method === 'POST')
        return { body: { recorded: 2, alreadyRecorded: 0 } };
      if (url.endsWith('/members'))
        return {
          body: [
            { id: 'm1', studentId: 's1', name: 'Anaya Rao', joinedOn: '2026-11-01' },
            { id: 'm2', studentId: 's2', name: 'Vihaan Iyer', joinedOn: '2026-11-01' },
          ],
        };
      if (url.endsWith('/sessions'))
        return { body: [{ id: 'ss1', sessionDate: today, topic: null, present: 0, absent: 0 }] };
      if (url.endsWith('/activities')) return { body: [chess] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<ActivitiesPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    expect(screen.queryByText('Add an activity')).not.toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: 'Open Chess Club' }));
    expect(screen.queryByRole('button', { name: /Close Chess Club/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Remove/ })).not.toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: `Take attendance for ${today}` }));
    await user.click(screen.getByLabelText('Vihaan Iyer came'));
    await user.click(screen.getByRole('button', { name: 'Save attendance' }));
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'POST')?.init.body))).toEqual({
      marks: [
        { studentId: 's1', present: true },
        { studentId: 's2', present: false },
      ],
    });
  });
  it('lets the office edit an activity, record an achievement and void a wrong one', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/achievements') && init.method === 'POST') return { status: 201, body: {} };
      if (url.endsWith('/achievements'))
        return {
          body: [
            {
              id: 'x1',
              activityId: 'a1',
              activityName: 'Chess Club',
              studentId: 's1',
              studentName: 'Anaya Rao',
              title: 'District runner-up',
              level: 'DISTRICT',
              achievedOn: '2026-11-10',
              note: null,
              voided: false,
              voidReason: null,
            },
          ],
        };
      if (url.endsWith('/void')) return { body: {} };
      if (url.endsWith('/activities/a1') && init.method === 'PATCH') return { body: chess };
      if (url.endsWith('/members'))
        return { body: [{ id: 'm1', studentId: 's1', name: 'Anaya Rao', joinedOn: '2026-11-01' }] };
      if (url.endsWith('/sessions')) return { body: [] };
      if (url.endsWith('/waitlist')) return { body: [] };
      if (url.endsWith('/activities')) return { body: [chess] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<ActivitiesPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: 'Open Chess Club' }));
    expect(await screen.findByText(/District runner-up/, { selector: 'li' })).toBeInTheDocument();

    const seats = screen.getByLabelText(/Seats in Chess Club/);
    await user.clear(seats);
    await user.type(seats, '20');
    await user.click(screen.getByRole('button', { name: 'Save Chess Club' }));
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'PATCH')?.init.body))).toMatchObject({
      capacity: 20,
      leadName: 'Mr Rao',
    });

    await user.selectOptions(screen.getByLabelText(/Student \(Chess Club\)/), 's1');
    await user.type(screen.getByLabelText('What was achieved'), 'Won the quiz');
    await user.selectOptions(screen.getByLabelText('Level'), 'STATE');
    await user.click(screen.getByRole('button', { name: 'Record achievement' }));
    expect(
      JSON.parse(
        String(calls.find((c) => c.url.endsWith('/achievements') && c.init.method === 'POST')?.init.body),
      ),
    ).toMatchObject({ studentId: 's1', title: 'Won the quiz', level: 'STATE' });

    await user.click(screen.getByRole('button', { name: 'Void District runner-up for Anaya Rao' }));
    const confirm = screen.getByRole('button', { name: 'Confirm void' });
    expect(confirm).toBeDisabled();
    await user.type(screen.getByLabelText('Why is this being voided?'), 'Entered against the wrong child');
    await user.click(confirm);
    expect(calls.some((c) => c.url.endsWith('/activity-achievements/x1/void'))).toBe(true);
  });
  it('queues a child for a full activity and gives the first in line the seat', async () => {
    let queue = [
      { id: 'w1', studentId: 's2', name: 'Kabir Shah', position: 1, addedAt: '2026-12-01T10:00:00Z' },
      { id: 'w2', studentId: 's3', name: 'Zoya Khan', position: 2, addedAt: '2026-12-02T10:00:00Z' },
    ];
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/house-standings')) return { body: [] };
      if (url.includes('/house-points')) return { body: [] };
      if (url.endsWith('/houses')) return { body: [] };
      if (url.endsWith('/members')) return { body: [] };
      if (url.endsWith('/sessions')) return { body: [] };
      if (url.endsWith('/achievements')) return { body: [] };
      if (url.endsWith('/waitlist') && init.method === 'POST') return { status: 201, body: { id: 'w3' } };
      if (url.endsWith('/waitlist')) return { body: queue };
      if (url.endsWith('/promote')) {
        queue = queue.slice(1).map((w) => ({ ...w, position: w.position - 1 }));
        return { body: { memberId: 'm9' } };
      }
      if (url.includes('/students?')) {
        return {
          body: {
            students: [
              { id: 's4', displayName: 'Ishaan Roy', status: 'ENROLLED', guardians: 1, schoolRef: 'A4' },
            ],
          },
        };
      }
      if (url.endsWith('/activities')) return { body: [{ ...chess, capacity: 1 }] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<ActivitiesPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: 'Open Chess Club' }));
    expect(await screen.findByRole('button', { name: 'Give Kabir Shah the seat' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Give Zoya Khan the seat' })).not.toBeInTheDocument();

    await user.type(screen.getByLabelText('Find a child to wait'), 'Ishaan');
    await user.click(screen.getAllByRole('button', { name: 'Search' }).at(-1)!);
    await user.click(await screen.findByRole('button', { name: 'Queue Ishaan Roy' }));
    expect(
      calls.some(
        (c) =>
          c.url.endsWith('/activities/a1/waitlist') &&
          c.init.method === 'POST' &&
          String(c.init.body).includes('s4'),
      ),
    ).toBe(true);

    await user.click(screen.getByRole('button', { name: 'Give Kabir Shah the seat' }));
    expect(calls.some((c) => c.url.endsWith('/activity-waitlist/w1/promote'))).toBe(true);
    expect(await screen.findByRole('button', { name: 'Give Zoya Khan the seat' })).toBeInTheDocument();
  });
});

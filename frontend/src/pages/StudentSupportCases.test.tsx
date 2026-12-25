import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Campus, Me } from '../api/types';
import { renderWithApp, stubFetch } from '../test/render';
import { StudentSupportPage } from './StudentSupportPage';

const counsellor: Me = {
  personId: 'p1',
  displayName: 'Kiran',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [{ roleKey: 'counsellor', scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' }],
  children: [],
  policyVersion: 'test',
};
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
const summary = (status: string) => ({
  id: 'c1',
  studentId: 'st1',
  studentName: 'Anaya Rao',
  category: 'WELLBEING',
  title: 'Settling in',
  status,
  reviewOn: '2026-11-01',
  reviewDue: false,
  openedOn: '2026-10-01',
});
const goal = {
  id: 'g1',
  goal: 'Read aloud unaided',
  targetOn: null,
  status: 'OPEN',
  outcomeNote: null,
  overdue: true,
  by: 'Kiran',
  at: '2026-11-02T09:00:00Z',
};

describe('StudentSupportPage cases', () => {
  it('opens a case for a child, shows why a save was refused, and then opens it', async () => {
    let refuse = true;
    let created = false;
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/students?limit=8&q=Anaya'))
        return { body: { students: [{ id: 'st1', displayName: 'Anaya Rao', schoolRef: 'S-1' }] } };
      if (url.endsWith('/students/st1/support-cases') && init.method === 'POST') {
        if (refuse) {
          refuse = false;
          return { status: 409, body: { code: 'case_open', detail: 'This child already has an open case.' } };
        }
        created = true;
        return { status: 201, body: summary('OPEN') };
      }
      if (url.includes('/support-cases/c1'))
        return {
          body: {
            summary: summary('OPEN'),
            closedReason: null,
            goals: [],
            referrals: [],
            files: [],
            notes: [],
          },
        };
      if (url.includes('/support-cases')) return { body: created ? [summary('OPEN')] : [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<StudentSupportPage me={counsellor} campuses={campuses} selectedCampusId="n" />);
    await screen.findByText('Open a case');
    await user.type(screen.getByLabelText('Find the child'), 'Anaya');
    await user.click(screen.getByRole('button', { name: 'Search' }));
    await user.click(await screen.findByRole('button', { name: 'Choose Anaya Rao' }));
    const open = screen.getByRole('button', { name: 'Open case' });
    expect(open).toBeDisabled();
    await user.type(screen.getByLabelText('Title'), 'Settling in');
    await user.click(open);
    expect(await screen.findByText('This child already has an open case.')).toBeInTheDocument();
    await user.click(open);
    expect(await screen.findByRole('button', { name: 'Start monitoring' })).toBeInTheDocument();
    const post = calls.filter(
      (c) => c.url.endsWith('/students/st1/support-cases') && c.init.method === 'POST',
    );
    expect(JSON.parse(String(post[1]!.init.body))).toEqual({ category: 'WELLBEING', title: 'Settling in' });
  });

  it('moves a case to monitoring and back, and ends goals as met or dropped', async () => {
    let status = 'OPEN';
    let goals: unknown[] = [goal, { ...goal, id: 'g2', goal: 'Join a club' }];
    let refuse = true;
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/status') && init.method === 'POST') {
        status = (JSON.parse(String(init.body)) as { status: string }).status;
        return { body: summary(status) };
      }
      if (url.includes('/support-goals/') && init.method === 'POST') {
        if (url.includes('g2') && refuse) {
          refuse = false;
          return { status: 409, body: { code: 'goal_ended', detail: 'That goal has already ended.' } };
        }
        const done = JSON.parse(String(init.body)) as { status: string };
        goals = goals.map((g) =>
          (g as { id: string }).id === (url.includes('g1') ? 'g1' : 'g2')
            ? { ...(g as object), status: done.status }
            : g,
        );
        return { body: {} };
      }
      if (url.includes('/support-cases/c1'))
        return {
          body: { summary: summary(status), closedReason: null, goals, referrals: [], files: [], notes: [] },
        };
      if (url.includes('/support-cases')) return { body: [summary(status)] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<StudentSupportPage me={counsellor} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: "Open Anaya Rao's case" }));
    expect(await screen.findAllByText('Past its date')).toHaveLength(2);
    await user.click(screen.getByRole('button', { name: 'Start monitoring' }));
    expect(await screen.findByRole('button', { name: 'Back to open' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Back to open' }));
    expect(await screen.findByRole('button', { name: 'Start monitoring' })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'End goal: Read aloud unaided' }));
    await user.click(screen.getByRole('button', { name: 'Mark as met' }));
    expect(await screen.findByText('Met')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'End goal: Join a club' }));
    const drop = screen.getByRole('button', { name: 'Drop this goal' });
    expect(drop).toBeDisabled();
    await user.type(screen.getByLabelText('How did it end?'), 'Moved away');
    await user.click(drop);
    expect(await screen.findByText('That goal has already ended.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    await user.click(screen.getByRole('button', { name: 'End goal: Join a club' }));
    await user.clear(screen.getByLabelText('How did it end?'));
    await user.type(screen.getByLabelText('How did it end?'), 'Moved away');
    await user.click(screen.getByRole('button', { name: 'Drop this goal' }));
    expect(await screen.findByText('Dropped')).toBeInTheDocument();
    const ended = calls.filter((c) => c.url.includes('/support-goals/g2/end'));
    expect(JSON.parse(String(ended[1]!.init.body))).toEqual({ status: 'DROPPED', note: 'Moved away' });
  });
});

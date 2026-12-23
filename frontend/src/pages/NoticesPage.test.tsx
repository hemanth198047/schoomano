import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { NoticesPage, canSend, isOffice } from './NoticesPage';

const base: Me = {
  personId: 'p1',
  displayName: 'Asha',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [{ roleKey: 'group_admin', scopeLevel: 'GROUP', scopeId: 't', scopeName: 'Nilgiri' }],
  children: [],
  policyVersion: 'test',
};
const teacher: Me = {
  ...base,
  roles: [{ roleKey: 'teacher', scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' }],
};
const parent: Me = { ...base, roles: [], children: [] };
const campuses: Campus[] = [
  { id: 'n', code: 'N', name: 'North Campus', timeZone: 'Asia/Kolkata', status: 'ACTIVE', legalEntity: 'X' },
];
const structure = {
  campusId: 'n',
  campusName: 'North',
  years: [],
  year: null,
  calendar: [],
  programmes: [
    {
      id: 'pr',
      code: 'C',
      name: 'CBSE',
      board: 'CBSE',
      boardDetail: null,
      terms: [],
      subjects: [],
      grades: [
        {
          id: 'g5',
          code: '5',
          name: 'Grade 5',
          ordinal: 5,
          sections: [{ id: 's5a', code: 'A', capacity: 40, students: 1 }],
        },
      ],
    },
  ],
};
const inbox = [
  {
    id: 'd1',
    kind: 'ATTENDANCE',
    title: 'Attendance update',
    body: 'Anaya was marked absent on 05 Oct 2026.',
    receivedAt: '2026-10-05T04:00:00Z',
    read: false,
  },
];

describe('NoticesPage', () => {
  it('knows who may write and who is office staff', () => {
    expect(canSend(teacher)).toBe(true);
    expect(canSend(parent)).toBe(false);
    expect(isOffice(teacher)).toBe(false);
    expect(isOffice(base)).toBe(true);
  });

  it('shows a parent their inbox, lets them mark read, and offers no composer', async () => {
    let read = false;
    const calls = stubFetch((url) => {
      if (url.endsWith('/read')) {
        read = true;
        return { status: 204 };
      }
      if (url.includes('/notices/mine')) return { body: inbox.map((n) => ({ ...n, read })) };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const { container } = renderWithApp(<NoticesPage me={parent} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText('Attendance update')).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Write a notice' })).not.toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(screen.getByRole('button', { name: /Mark "Attendance update" as read/ }));
    await screen.findByText('No notices yet').catch(() => undefined);
    expect(calls.some((c) => c.url.endsWith('/d1/read'))).toBe(true);
    expect(screen.queryByText('New')).not.toBeInTheDocument();
  });

  it('makes a teacher choose a class, then reports how many people were reached', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/notices/mine')) return { body: [] };
      if (url.endsWith('/notices') && init.method === 'POST')
        return { status: 201, body: { id: 'n1', people: 2 } };
      if (url.endsWith('/notices')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const { container } = renderWithApp(
      <NoticesPage me={teacher} campuses={campuses} selectedCampusId="n" />,
    );
    await userEvent.type(await screen.findByLabelText(/^Title/), 'Sports day moved');
    await userEvent.type(screen.getByLabelText(/^Message/), 'Now on Friday.');
    const send = screen.getByRole('button', { name: 'Send notice' });
    expect(send).toBeDisabled();
    await userEvent.selectOptions(screen.getByLabelText(/^To/), 's5a');
    expect(send).toBeEnabled();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(send);
    expect(await screen.findByText('Sent to 2 people.')).toBeInTheDocument();
    const post = calls.find((c) => c.init.method === 'POST')!;
    expect(JSON.parse(String(post.init.body))).toMatchObject({ title: 'Sports day moved', sectionId: 's5a' });
  });
  it('lets the office write to everyone in a programme, and not a teacher', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/notices/mine')) return { body: [] };
      if (url.endsWith('/notices') && init.method === 'POST')
        return { status: 201, body: { id: 'n1', people: 9 } };
      if (url.endsWith('/notices')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<NoticesPage me={base} campuses={campuses} selectedCampusId="n" />);
    await userEvent.type(await screen.findByLabelText(/^Title/), 'Exam week');
    await userEvent.type(screen.getByLabelText(/^Message/), 'Papers start Monday.');
    await userEvent.selectOptions(screen.getByLabelText(/^To/), 'Everyone in CBSE');
    await userEvent.click(screen.getByRole('button', { name: 'Send notice' }));
    expect(await screen.findByText('Sent to 9 people.')).toBeInTheDocument();
    const post = calls.find((c) => c.init.method === 'POST')!;
    expect(JSON.parse(String(post.init.body))).toMatchObject({ programmeId: 'pr', sectionId: null });
  });

  it('lets the office write to one family after finding the child', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure'))
        return { body: { ...structure, year: { id: 'y1', label: '2026-27' } } };
      if (url.includes('/notices/mine')) return { body: [] };
      if (url.includes('/students?'))
        return { body: { students: [{ id: 'k1', displayName: 'Zoya', schoolRef: 'STU-1', guardians: 2 }] } };
      if (url.endsWith('/notices') && init.method === 'POST')
        return { status: 201, body: { id: 'n1', people: 2 } };
      if (url.endsWith('/notices')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<NoticesPage me={base} campuses={campuses} selectedCampusId="n" />);
    await userEvent.type(await screen.findByLabelText(/^Title/), 'Meeting request');
    await userEvent.type(screen.getByLabelText(/^Message/), 'Please see the principal.');
    await userEvent.selectOptions(screen.getByLabelText(/^To/), 'One family…');
    expect(screen.getByRole('button', { name: 'Send notice' })).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/Find the child/), 'Zoy');
    await userEvent.click(screen.getByRole('button', { name: 'Search' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Send to the family of Zoya' }));
    await userEvent.click(screen.getByRole('button', { name: 'Send notice' }));
    expect(await screen.findByText('Sent to 2 people.')).toBeInTheDocument();
    const post = calls.find((c) => c.init.method === 'POST')!;
    expect(JSON.parse(String(post.init.body))).toMatchObject({
      familyOfStudentId: 'k1',
      programmeId: null,
      sectionId: null,
    });
  });

  it('shows a teacher only their classes', async () => {
    stubFetch((url) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/notices/mine')) return { body: [] };
      if (url.endsWith('/notices')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<NoticesPage me={teacher} campuses={campuses} selectedCampusId="n" />);
    await screen.findByLabelText(/^Title/);
    expect(screen.queryByRole('option', { name: 'Everyone in CBSE' })).not.toBeInTheDocument();
  });

  it('schedules a notice for later and cancels one that is waiting', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/notices/mine')) return { body: [] };
      if (url.endsWith('/notices/scheduled'))
        return {
          body: [
            {
              id: 'sc1',
              title: 'Kit reminder',
              audience: 'Grade 5 A',
              sendAt: '2026-12-05T03:30:00Z',
              status: 'SCHEDULED',
              by: 'Ravi Kumar',
              mine: true,
              error: null,
            },
          ],
        };
      if (url.includes('/notices/scheduled/sc1/cancel')) return { body: { cancelled: true } };
      if (url.endsWith('/notices/scheduled/sc1/time') && init.method === 'PUT')
        return { body: { sendAt: 'x' } };
      if (url.endsWith('/notices') && init.method === 'POST')
        return { status: 201, body: { id: 'sc2', scheduled: true, sendAt: 'x' } };
      if (url.endsWith('/notices')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<NoticesPage me={teacher} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText('Waiting to be sent')).toBeInTheDocument();
    await userEvent.type(await screen.findByLabelText(/^Title/), 'Sports day');
    await userEvent.type(screen.getByLabelText(/^Message/), 'Friday at 9.');
    await userEvent.selectOptions(screen.getByLabelText(/^To/), 's5a');
    await userEvent.type(screen.getByLabelText(/^Send later/), '2026-12-04T18:00');
    await userEvent.click(screen.getByRole('button', { name: 'Schedule notice' }));
    expect(await screen.findByText(/^Scheduled for/)).toBeInTheDocument();
    const post = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/notices'))!;
    expect(JSON.parse(String(post.init.body))).toMatchObject({ sendAt: '2026-12-04T18:00:00+05:30' });
    await userEvent.click(screen.getByRole('button', { name: 'Change time for Kit reminder' }));
    await userEvent.type(screen.getByLabelText('New time for Kit reminder'), '2026-12-06T09:30');
    await userEvent.click(screen.getByRole('button', { name: 'Save new time for Kit reminder' }));
    const put = calls.find((c) => c.init.method === 'PUT')!;
    expect(JSON.parse(String(put.init.body))).toEqual({ sendAt: '2026-12-06T09:30:00+05:30' });
    await userEvent.click(screen.getByRole('button', { name: 'Cancel scheduled notice Kit reminder' }));
    expect(calls.some((c) => c.url.endsWith('/notices/scheduled/sc1/cancel'))).toBe(true);
  });

  it('sends chosen files with a scheduled notice', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/notices/mine')) return { body: [] };
      if (url.endsWith('/notices/scheduled/sc2/files') && init.method === 'POST')
        return { status: 201, body: [] };
      if (url.endsWith('/notices') && init.method === 'POST')
        return { status: 201, body: { id: 'sc2', scheduled: true, sendAt: 'x' } };
      if (url.endsWith('/notices') || url.endsWith('/notices/scheduled')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<NoticesPage me={teacher} campuses={campuses} selectedCampusId="n" />);
    await userEvent.type(await screen.findByLabelText(/^Title/), 'Sports day');
    await userEvent.type(screen.getByLabelText(/^Message/), 'Form attached.');
    await userEvent.selectOptions(screen.getByLabelText(/^To/), 's5a');
    await userEvent.type(screen.getByLabelText(/^Send later/), '2026-12-04T18:00');
    await userEvent.upload(
      screen.getByLabelText(/^Files/),
      new File(['%PDF'], 'form.pdf', { type: 'application/pdf' }),
    );
    await userEvent.click(screen.getByRole('button', { name: 'Schedule notice' }));
    expect(await screen.findByText(/^Scheduled for/)).toBeInTheDocument();
    expect(
      calls.some((c) => c.url.endsWith('/notices/scheduled/sc2/files') && c.init.method === 'POST'),
    ).toBe(true);
  });

  it('shows how many have read a sent notice and who has not', async () => {
    stubFetch((url) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/notices/mine')) return { body: [] };
      if (url.endsWith('/n1/receipts'))
        return {
          body: [
            { name: 'Meena Rao', readAt: null },
            { name: 'Kiran Shah', readAt: '2026-11-30T05:00:00Z' },
          ],
        };
      if (url.endsWith('/notices'))
        return {
          body: [
            {
              id: 'n1',
              title: 'Sports day moved',
              audience: 'Grade 5 A',
              createdAt: '2026-11-30T04:00:00Z',
              people: 2,
              read: 1,
              smsSent: 0,
              smsWaiting: 0,
              smsFailed: 0,
              smsSkipped: 0,
            },
          ],
        };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<NoticesPage me={teacher} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText(/read by\s*1/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Who has read Sports day moved' }));
    const readers = await screen.findByRole('list', { name: 'Readers of Sports day moved' });
    expect(readers.textContent).toContain('Meena Rao: not read yet');
    expect(readers.textContent).toContain('Kiran Shah: read');
  });
  it('starts a notice from a saved template and saves new wording', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/notices/mine')) return { body: [] };
      if (url.endsWith('/notice-templates') && init.method === 'POST')
        return { status: 201, body: { id: 't2', title: 'Fee reminder', body: 'Fees are due.', by: 'Ravi' } };
      if (url.endsWith('/notice-templates'))
        return {
          body: [{ id: 't1', title: 'Holiday notice', body: 'School is closed tomorrow.', by: 'Asha' }],
        };
      if (url.endsWith('/notices')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<NoticesPage me={teacher} campuses={campuses} selectedCampusId="n" />);
    await userEvent.selectOptions(await screen.findByLabelText(/Start from a template/), 't1');
    expect(screen.getByLabelText(/^Title/)).toHaveValue('Holiday notice');
    expect(screen.getByLabelText(/^Message/)).toHaveValue('School is closed tomorrow.');
    await userEvent.clear(screen.getByLabelText(/^Title/));
    await userEvent.type(screen.getByLabelText(/^Title/), 'Fee reminder');
    await userEvent.click(screen.getByRole('button', { name: 'Save as a template' }));
    const post = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/notice-templates'))!;
    expect(JSON.parse(String(post.init.body))).toMatchObject({ title: 'Fee reminder' });
    expect(await screen.findByText('Saved as a template.')).toBeInTheDocument();
  });
});

import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { TimetablePage, canPlan } from './TimetablePage';

const admin: Me = {
  personId: 'p1',
  displayName: 'Asha',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [{ roleKey: 'group_admin', scopeLevel: 'GROUP', scopeId: 't', scopeName: 'Nilgiri' }],
  children: [],
  policyVersion: 'test',
};
const teacher: Me = {
  ...admin,
  roles: [{ roleKey: 'teacher', scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' }],
};
const campuses: Campus[] = [
  { id: 'n', code: 'N', name: 'North Campus', timeZone: 'Asia/Kolkata', status: 'ACTIVE', legalEntity: 'X' },
];
const structure = {
  campusId: 'n',
  campusName: 'North Campus',
  years: [],
  year: { id: 'y1', label: '2026-27', startsOn: '2026-06-01', endsOn: '2027-03-31', status: 'ACTIVE' },
  calendar: [],
  programmes: [
    {
      id: 'pr',
      code: 'CBSE-K12',
      name: 'CBSE',
      board: 'CBSE',
      boardDetail: null,
      terms: [],
      subjects: [{ id: 'sub1', code: 'MATH', name: 'Mathematics', status: 'ACTIVE' }],
      grades: [
        {
          id: 'g8',
          code: '8',
          name: 'Grade 8',
          ordinal: 8,
          sections: [{ id: 's8a', code: 'A', capacity: 40, students: 0 }],
        },
      ],
    },
  ],
};
const periods = [
  { id: 'p1', ordinal: 1, label: 'Period 1', startsAt: '08:30:00', endsAt: '09:15:00', kind: 'LESSON' },
  { id: 'p2', ordinal: 2, label: 'Break', startsAt: '09:15:00', endsAt: '09:30:00', kind: 'BREAK' },
];

function api(extra: Record<string, unknown> = {}) {
  return stubFetch((url) => {
    if (url.includes('/timetable/me')) {
      return {
        body: [
          {
            date: '2027-01-11',
            periodOrdinal: 1,
            periodLabel: 'Period 1',
            startsAt: '08:30:00',
            endsAt: '09:15:00',
            sectionLabel: 'Grade 8 A',
            subjectName: 'Mathematics',
            roomName: null,
            coverFor: 'Ravi',
          },
        ],
      };
    }
    if (url.includes('/academic-structure')) return { body: structure };
    if (url.includes('/periods')) return { body: periods };
    if (url.includes('/teachers')) return { body: [{ id: 't1', name: 'Sunita' }] };
    if (url.includes('/timetable/status'))
      return { body: extra.status ?? { status: 'DRAFT', version: 0, publishedAt: null, clashes: [] } };
    if (url.includes('/timetable/publish')) {
      return {
        status: 409,
        body: {
          code: 'publish_rejected',
          detail: 'The timetable has clashes.',
          problems: ['Ravi teaches two classes in Period 1 on Monday.'],
        },
      };
    }
    if (url.includes('/timetable')) return { body: [] };
    if (url.includes('/substitutions')) return { body: [] };
    return { status: 404, body: { code: 'not_found', detail: 'no' } };
  });
}

describe('TimetablePage', () => {
  beforeEach(() => api());

  it('only administrators get the planner', () => {
    expect(canPlan(admin)).toBe(true);
    expect(canPlan(teacher)).toBe(false);
  });

  it('shows a teacher their day, marking lessons they cover', async () => {
    const { container } = renderWithApp(
      <TimetablePage me={teacher} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText(/Covering for Ravi/)).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Plan the week' })).not.toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });

  it('lets an administrator choose a class and shows the week with breaks', async () => {
    const { container } = renderWithApp(
      <TimetablePage me={admin} campuses={campuses} selectedCampusId="n" />,
    );
    await userEvent.selectOptions(await screen.findByLabelText('Class'), 's8a');
    expect(await screen.findByRole('table', { name: /Weekly timetable/ })).toBeInTheDocument();
    expect(screen.getAllByText('Break').length).toBeGreaterThan(0);
    expect(await screen.findByRole('button', { name: 'Add lesson' })).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });

  it('explains clashes in words when publishing is refused', async () => {
    renderWithApp(<TimetablePage me={admin} campuses={campuses} selectedCampusId="n" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Publish timetable' }));
    expect(await screen.findByText(/Ravi teaches two classes in Period 1/)).toBeInTheDocument();
  });

  it('swaps two lessons of the class and shows the clash reason when refused', async () => {
    const lesson = (id: string, day: number, ordinal: number, subject: string, teacher: string) => ({
      id,
      sectionId: 's8a',
      sectionLabel: 'Grade 8 A',
      day,
      periodId: `p${ordinal}`,
      periodOrdinal: ordinal,
      periodLabel: `Period ${ordinal}`,
      subjectId: subject,
      subjectName: subject,
      teacherId: teacher,
      teacherName: teacher,
      roomId: null,
      roomName: null,
    });
    let refuse = true;
    const calls = stubFetch((url, init) => {
      if (url.includes('/timetable/me')) return { body: [] };
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/periods'))
        return {
          body: [
            {
              id: 'p1',
              ordinal: 1,
              label: 'Period 1',
              startsAt: '08:30:00',
              endsAt: '09:15:00',
              kind: 'LESSON',
            },
            {
              id: 'p3',
              ordinal: 3,
              label: 'Period 3',
              startsAt: '09:30:00',
              endsAt: '10:15:00',
              kind: 'LESSON',
            },
          ],
        };
      if (url.includes('/teachers')) return { body: [] };
      if (url.includes('/timetable/status'))
        return { body: { status: 'DRAFT', version: 0, publishedAt: null, clashes: [] } };
      if (url.endsWith('/swap') && init.method === 'POST') {
        if (refuse) {
          refuse = false;
          return {
            status: 409,
            body: { code: 'timetable_rejected', detail: 'Sunita is already teaching at that time.' },
          };
        }
        return { body: [] };
      }
      if (url.includes('/timetable'))
        return { body: [lesson('e1', 1, 1, 'Maths', 'Ravi'), lesson('e2', 1, 3, 'Science', 'Sunita')] };
      if (url.includes('/substitutions')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<TimetablePage me={admin} campuses={campuses} selectedCampusId="n" />);
    await userEvent.selectOptions(await screen.findByLabelText('Class'), 's8a');
    await userEvent.click(await screen.findByRole('button', { name: 'Swap Maths on Monday, Period 1' }));
    await userEvent.click(screen.getByRole('button', { name: 'Swap with Science on Monday, Period 3' }));
    expect(await screen.findByText(/Sunita is already teaching/)).toBeInTheDocument();
    expect(JSON.parse(String(calls.find((c) => c.url.endsWith('/e1/swap'))?.init.body))).toEqual({
      withEntryId: 'e2',
    });
    // The first lesson stays chosen after a refusal, so the office can pick another partner or retry.
    await userEvent.click(screen.getByRole('button', { name: 'Swap with Science on Monday, Period 3' }));
    expect(await screen.findByText('Lessons swapped.')).toBeInTheDocument();
  });

  it('lets an administrator choose which periods run on Saturday', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/timetable/me')) return { body: [] };
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/periods')) return { body: periods };
      if (url.includes('/teachers')) return { body: [] };
      if (url.includes('/timetable/status'))
        return { body: { status: 'DRAFT', version: 0, publishedAt: null, clashes: [] } };
      if (url.includes('/timetable')) return { body: [] };
      if (url.includes('/substitutions')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: init.method ?? 'no' } };
    });
    renderWithApp(<TimetablePage me={admin} campuses={campuses} selectedCampusId="n" />);
    const box = await screen.findByRole('checkbox', { name: 'Period 1' });
    expect(box).toBeChecked();
    await userEvent.click(box);
    expect(await screen.findByText('Period 1 is no longer held on Saturdays.')).toBeInTheDocument();
    const put = calls.find((c) => c.init.method === 'PUT' && c.url.includes('/periods'));
    expect(JSON.parse(String(put?.init.body)).periods[0]).toMatchObject({ ordinal: 1, onSaturday: false });
  });

  it('lists lessons whose teacher is on approved leave and prefills the cover form', async () => {
    stubFetch((url) => {
      if (url.includes('/timetable/me')) return { body: [] };
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/periods')) return { body: periods };
      if (url.includes('/teachers')) return { body: [] };
      if (url.includes('/substitutions/needed'))
        return {
          body: [
            {
              leaveRequestId: 'l1',
              teacherId: 't9',
              teacherName: 'Ravi',
              onDate: '2027-01-11',
              entryId: 'e1',
              sectionLabel: 'Grade 8 A',
              periodOrdinal: 1,
              periodLabel: 'Period 1',
              subjectName: 'Mathematics',
              halfDay: 'FIRST',
            },
          ],
        };
      if (url.includes('/timetable/status'))
        return { body: { status: 'DRAFT', version: 0, publishedAt: null, clashes: [] } };
      if (url.includes('/timetable'))
        return {
          body: [
            {
              id: 'e1',
              sectionId: 's8a',
              sectionLabel: 'Grade 8 A',
              day: 1,
              periodId: 'p1',
              periodOrdinal: 1,
              periodLabel: 'Period 1',
              subjectId: 'm',
              subjectName: 'Mathematics',
              teacherId: 't9',
              teacherName: 'Ravi',
              roomId: null,
              roomName: null,
            },
          ],
        };
      if (url.includes('/substitutions')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<TimetablePage me={admin} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText(/first half-day leave/)).toBeInTheDocument();
    await userEvent.click(
      screen.getByRole('button', { name: 'Arrange cover for Ravi, Period 1 on 2027-01-11' }),
    );
    expect(screen.getByLabelText(/Reason/)).toHaveValue('Teacher on approved leave');
    expect(
      within(screen.getByRole('form', { name: 'Arrange a substitute' })).getByLabelText(/Date/),
    ).toHaveValue('2027-01-11');
  });
});

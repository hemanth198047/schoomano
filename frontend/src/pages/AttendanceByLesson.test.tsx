import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Me } from '../api/types';
import { renderWithApp, stubFetch } from '../test/render';
import { GuardianAttendance, LessonRegister } from './AttendanceByLesson';

const base: Me = {
  personId: 'p1',
  displayName: 'Meera',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [],
  children: [
    { studentId: 's1', displayName: 'Anaya', schoolRef: 'A1', capabilities: ['VIEW_ATTENDANCE'] },
    { studentId: 's2', displayName: 'Vivaan', schoolRef: 'A2', capabilities: ['PAY_FEES'] },
  ],
  policyVersion: 'test',
};

describe('attendance by lesson', () => {
  it('lets the lesson teacher mark who is in the room', async () => {
    const posts: unknown[] = [];
    const day = {
      sectionLabel: 'Grade 7 A',
      lessons: [
        {
          periodId: 'p4',
          ordinal: 4,
          label: 'Period 4',
          startsAt: '11:00',
          endsAt: '11:40',
          subject: 'Maths',
          teacher: 'Ravi',
          substituted: false,
          taken: false,
          mayMark: true,
        },
        {
          periodId: 'p5',
          ordinal: 5,
          label: 'Period 5',
          startsAt: '11:40',
          endsAt: '12:20',
          subject: 'Science',
          teacher: 'Sunita',
          substituted: false,
          taken: false,
          mayMark: false,
        },
      ],
      students: [{ id: 's1', name: 'Anaya Rao' }],
      marks: [],
    };
    stubFetch((_url, init) => {
      if (init.method === 'POST') {
        posts.push(JSON.parse(String(init.body)));
        return {
          status: 200,
          body: { ...day, marks: [{ periodId: 'p4', studentId: 's1', status: 'ABSENT' }] },
        };
      }
      return { body: day };
    });
    const user = userEvent.setup();
    renderWithApp(<LessonRegister sectionId="sec" date="2026-12-15" />);
    await user.click(await screen.findByRole('button', { name: 'Mark Maths, Period 4' }));
    await user.click(screen.getByRole('button', { name: 'Absent, Anaya Rao' }));
    await user.click(screen.getByRole('button', { name: 'Save lesson attendance' }));
    await screen.findByRole('button', { name: 'Mark Maths, Period 4' });
    expect(posts).toEqual([
      { date: '2026-12-15', periodId: 'p4', marks: [{ studentId: 's1', status: 'ABSENT' }] },
    ]);
    // A lesson that is somebody else's can be looked at, not marked.
    await user.click(screen.getByRole('button', { name: 'View Science, Period 5' }));
    expect(screen.queryByRole('button', { name: 'Save lesson attendance' })).not.toBeInTheDocument();
  });

  it("shows a guardian their child's days and the lessons missed", async () => {
    stubFetch((url) => {
      if (url.includes('/period-attendance'))
        return {
          body: {
            lessons: [
              {
                date: '2026-12-14',
                ordinal: 5,
                label: 'Period 5',
                subject: 'Science',
                status: 'ABSENT',
                dayStatus: 'PRESENT',
              },
            ],
            missed: 1,
            late: 0,
            missedWhilePresentForTheDay: 1,
          },
        };
      return {
        body: {
          days: [{ date: '2026-12-10', status: 'ABSENT', classLabel: '7 A' }],
          present: 9,
          absent: 1,
          late: 0,
          leave: 0,
        },
      };
    });
    renderWithApp(<GuardianAttendance me={base} />);
    expect(await screen.findByText(/Present 9 · Absent 1/)).toBeInTheDocument();
    expect(await screen.findByText('Absent from 1 lesson; late to 0.')).toBeInTheDocument();
    expect(screen.getByText(/marked present in the morning register/)).toBeInTheDocument();
    expect(screen.getByText(/Science \(Period 5\): absent/)).toBeInTheDocument();
    // Only a child the guardian may see attendance for is offered.
    expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
  });
});

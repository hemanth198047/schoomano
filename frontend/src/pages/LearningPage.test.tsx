import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { LearningPage, canEditSyllabus, canTeach } from './LearningPage';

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
      subjects: [{ id: 'sci', code: 'SCI', name: 'Science', status: 'ACTIVE' }],
      grades: [
        {
          id: 'g5',
          code: 'G5',
          name: 'Grade 5',
          ordinal: 5,
          sections: [{ id: 's5a', code: 'A', capacity: 40, students: 3 }],
        },
      ],
    },
  ],
};
const hw = {
  id: 'h1',
  sectionId: 's5a',
  subjectId: 'sci',
  subjectName: 'Science',
  title: 'Draw a plant',
  instructions: 'Label five parts',
  assignedOn: '2026-11-25',
  dueOn: '2026-11-28',
  status: 'ACTIVE',
};
const coverage = (covered: boolean) => ({
  subjectId: 'sci',
  total: 2,
  covered: covered ? 1 : 0,
  units: [
    {
      id: 'u1',
      ordinal: 1,
      title: 'Plants and seeds',
      outcomes: null,
      coveredOn: covered ? '2026-11-25' : null,
    },
    { id: 'u2', ordinal: 2, title: 'Water cycle', outcomes: null, coveredOn: null },
  ],
});

describe('LearningPage', () => {
  it('knows who teaches and who edits the syllabus', () => {
    expect(canTeach(teacher)).toBe(true);
    expect(canEditSyllabus(teacher)).toBe(false);
    expect(canEditSyllabus(base)).toBe(true);
  });

  it('lists homework, sets new homework, and marks a unit as covered', async () => {
    let covered = false;
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/homework') && init.method === 'POST') return { body: hw };
      if (url.endsWith('/homework')) return { body: [hw] };
      if (url.endsWith('/coverage') && init.method === 'POST') {
        covered = true;
        return { body: {} };
      }
      if (url.includes('/coverage?')) return { body: coverage(covered) };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const { container } = renderWithApp(
      <LearningPage me={teacher} campuses={campuses} selectedCampusId="n" />,
    );
    await userEvent.selectOptions(await screen.findByLabelText('Class'), 's5a');
    expect(await screen.findByRole('button', { name: 'Cancel Draw a plant' })).toBeInTheDocument();
    const subjects = screen.getAllByLabelText('Subject');
    await userEvent.selectOptions(subjects[0]!, 'sci');
    await userEvent.type(screen.getByLabelText('Title'), 'Read chapter 4');
    await userEvent.type(screen.getByLabelText('Due on'), '2026-12-01');
    await userEvent.click(screen.getByRole('button', { name: 'Set homework' }));
    const post = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/homework'))!;
    expect(JSON.parse(String(post.init.body))).toMatchObject({
      subjectId: 'sci',
      title: 'Read chapter 4',
      dueOn: '2026-12-01',
    });

    await userEvent.selectOptions(screen.getAllByLabelText('Subject')[1]!, 'sci');
    expect(await screen.findByText('0 of 2 units covered (0%)')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(screen.getByRole('button', { name: 'Mark Plants and seeds as covered' }));
    expect(await screen.findByText('1 of 2 units covered (50%)')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add unit' })).not.toBeInTheDocument();
  });

  it('lets an administrator add a syllabus unit', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/homework')) return { body: [] };
      if (url.includes('/curriculum') && init.method === 'POST') return { body: {} };
      if (url.includes('/coverage?')) return { body: { subjectId: 'sci', total: 0, covered: 0, units: [] } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<LearningPage me={base} campuses={campuses} selectedCampusId="n" />);
    await userEvent.selectOptions(await screen.findByLabelText('Class'), 's5a');
    await userEvent.selectOptions((await screen.findAllByLabelText('Subject'))[1]!, 'sci');
    await userEvent.type(await screen.findByLabelText('Unit title'), 'Photosynthesis');
    await userEvent.click(screen.getByRole('button', { name: 'Add unit' }));
    const post = calls.find((c) => c.url.includes('/grade-levels/g5/curriculum'))!;
    expect(JSON.parse(String(post.init.body))).toMatchObject({ subjectId: 'sci', title: 'Photosynthesis' });
  });
  it('lets an administrator rename, move and remove units, and hides remove for a covered one', async () => {
    const units = [
      { id: 'u1', ordinal: 1, title: 'Plants', outcomes: null, coveredOn: '2026-11-01' },
      { id: 'u2', ordinal: 2, title: 'Water', outcomes: 'Know the cycle', coveredOn: null },
    ];
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/homework')) return { body: [] };
      if (url.includes('/curriculum-units/') && init.method) return { body: {} };
      if (url.includes('/coverage?')) return { body: { subjectId: 'sci', total: 2, covered: 1, units } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<LearningPage me={base} campuses={campuses} selectedCampusId="n" />);
    await userEvent.selectOptions(await screen.findByLabelText('Class'), 's5a');
    await userEvent.selectOptions((await screen.findAllByLabelText('Subject'))[1]!, 'sci');
    expect(await screen.findByRole('button', { name: 'Move Water up' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Remove Plants' })).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'Move Water up' }));
    const move = calls.find((c) => c.url.endsWith('/curriculum-units/u2/move'))!;
    expect(JSON.parse(String(move.init.body))).toEqual({ direction: 'UP' });

    await userEvent.click(screen.getByRole('button', { name: 'Edit Water' }));
    const title = screen.getAllByLabelText('Unit title')[0]!;
    await userEvent.clear(title);
    await userEvent.type(title, 'The water cycle');
    await userEvent.click(screen.getByRole('button', { name: 'Save unit' }));
    const patch = calls.find((c) => c.init.method === 'PATCH')!;
    expect(JSON.parse(String(patch.init.body))).toEqual({
      title: 'The water cycle',
      outcomes: 'Know the cycle',
    });

    await userEvent.click(screen.getByRole('button', { name: 'Remove Water' }));
    expect(calls.some((c) => c.init.method === 'DELETE' && c.url.endsWith('/curriculum-units/u2'))).toBe(
      true,
    );
  });
  it('lets a teacher record who handed in homework, with a comment', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/submissions'))
        return {
          body: [
            {
              studentId: 's1',
              studentName: 'Anaya Rao',
              status: null,
              feedback: null,
              markedAt: null,
              acknowledgedAt: null,
            },
            {
              studentId: 's2',
              studentName: 'Vihaan Iyer',
              status: 'LATE',
              feedback: 'Next time',
              markedAt: '2026-11-29T04:00:00Z',
              acknowledgedAt: '2026-11-29T05:00:00Z',
            },
          ],
        };
      if (url.includes('/submissions/') && init.method === 'PUT') return { body: {} };
      if (url.endsWith('/homework')) return { body: [hw] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<LearningPage me={teacher} campuses={campuses} selectedCampusId="n" />);
    await userEvent.selectOptions(await screen.findByLabelText('Class'), 's5a');
    await userEvent.click(await screen.findByRole('button', { name: 'Who handed in Draw a plant' }));
    expect(await screen.findByText(/Handed in late, seen by a parent/)).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('Comment for Anaya Rao'), 'Lovely drawing');
    await userEvent.click(screen.getByRole('button', { name: 'Handed in: Anaya Rao' }));
    const put = calls.find((c) => c.init.method === 'PUT')!;
    expect(put.url).toContain('/homework/h1/submissions/s1');
    expect(JSON.parse(String(put.init.body))).toEqual({ status: 'SUBMITTED', feedback: 'Lovely drawing' });
  });

  it('lets a teacher write a lesson plan for a unit and edit only their own', async () => {
    let plans: unknown[] = [
      {
        id: 'l1',
        unitId: 'u1',
        title: 'Colleague plan',
        objectives: 'Name the parts of a seed',
        activities: null,
        resources: null,
        periods: 1,
        authorId: 'other',
        author: 'Sunita',
        updatedAt: '2026-11-20T09:00:00Z',
        files: [],
      },
    ];
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/homework')) return { body: [] };
      if (url.endsWith('/lesson-plans') && init.method === 'POST') {
        plans = [
          ...plans,
          {
            id: 'l2',
            unitId: 'u1',
            title: 'My plan',
            objectives: 'Grow a bean',
            activities: null,
            resources: null,
            periods: 2,
            authorId: teacher.personId,
            author: 'Ravi',
            updatedAt: '2026-11-30T09:00:00Z',
            files: [],
          },
        ];
        return { body: {} };
      }
      if (url.endsWith('/lesson-plans')) return { body: plans };
      if (url.includes('/coverage?')) return { body: coverage(false) };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<LearningPage me={teacher} campuses={campuses} selectedCampusId="n" />);
    await user.selectOptions(await screen.findByLabelText('Class'), 's5a');
    await user.selectOptions((await screen.findAllByLabelText('Subject'))[1]!, 'sci');
    await user.click(await screen.findByRole('button', { name: 'Lesson plans for Plants and seeds' }));
    expect(await screen.findByText('Colleague plan')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Edit plan Colleague plan/ })).not.toBeInTheDocument();
    const add = screen.getByRole('button', { name: 'Add plan' });
    expect(add).toBeDisabled();
    await user.type(screen.getByLabelText('Plan title'), 'My plan');
    await user.type(screen.getByLabelText(/Objectives/), 'Grow a bean');
    await user.clear(screen.getByLabelText('Periods needed'));
    await user.type(screen.getByLabelText('Periods needed'), '2');
    await user.click(add);
    expect(await screen.findByRole('button', { name: 'Edit plan My plan' })).toBeInTheDocument();
    const post = calls.find((c) => c.url.endsWith('/lesson-plans') && c.init.method === 'POST')!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      title: 'My plan',
      objectives: 'Grow a bean',
      periods: 2,
    });
  });

  it('lets the author attach and remove plan files, and lets a colleague only download them', async () => {
    Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:f'), revokeObjectURL: vi.fn() });
    const file = {
      id: 'f1',
      fileName: 'worksheet.pdf',
      contentType: 'application/pdf',
      sizeBytes: 10,
      by: 'Ravi',
      at: '2026-11-30T09:00:00Z',
    };
    const plan = (id: string, authorId: string, files: unknown[]) => ({
      id,
      unitId: 'u1',
      title: id === 'l1' ? 'Colleague plan' : 'My plan',
      objectives: 'Name the parts of a seed',
      activities: null,
      resources: null,
      periods: 1,
      authorId,
      author: 'Someone',
      updatedAt: '2026-11-20T09:00:00Z',
      files,
    });
    let mine: unknown[] = [file];
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/homework')) return { body: [] };
      if (url.endsWith('/lesson-plans/l2/files') && init.method === 'POST') return { status: 201, body: {} };
      if (url.endsWith('/lesson-plans/l2/files/f1') && init.method === 'DELETE') {
        mine = [];
        return { body: {} };
      }
      if (url.includes('/lesson-plans/l') && url.includes('/files/f1')) return { body: {} };
      if (url.endsWith('/lesson-plans'))
        return { body: [plan('l1', 'other', [file]), plan('l2', teacher.personId, mine)] };
      if (url.includes('/coverage?')) return { body: coverage(false) };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<LearningPage me={teacher} campuses={campuses} selectedCampusId="n" />);
    await user.selectOptions(await screen.findByLabelText('Class'), 's5a');
    await user.selectOptions((await screen.findAllByLabelText('Subject'))[1]!, 'sci');
    await user.click(await screen.findByRole('button', { name: 'Lesson plans for Plants and seeds' }));
    expect(await screen.findByText('Colleague plan')).toBeInTheDocument();
    // A colleague's plan: download only, no remove, no attach.
    expect(screen.queryByLabelText('Attach a file to Colleague plan')).not.toBeInTheDocument();
    const theirs = within(screen.getByRole('list', { name: 'Files on Colleague plan' }));
    expect(theirs.queryByRole('button', { name: /Remove file/ })).not.toBeInTheDocument();
    await user.click(theirs.getByRole('button', { name: 'Download worksheet.pdf' }));
    await vi.waitFor(() => expect(calls.some((c) => c.url.endsWith('/lesson-plans/l1/files/f1'))).toBe(true));
    // Your own plan: attach and remove.
    await user.upload(
      screen.getByLabelText('Attach a file to My plan'),
      new File(['%PDF-1.4'], 'new.pdf', { type: 'application/pdf' }),
    );
    await vi.waitFor(() =>
      expect(calls.some((c) => c.url.endsWith('/lesson-plans/l2/files') && c.init.method === 'POST')).toBe(
        true,
      ),
    );
    await user.click(screen.getByRole('button', { name: 'Remove file worksheet.pdf' }));
    await vi.waitFor(() =>
      expect(
        calls.some((c) => c.url.endsWith('/lesson-plans/l2/files/f1') && c.init.method === 'DELETE'),
      ).toBe(true),
    );
  });

  it("shows the day's timetable and lets a teacher log what was taught", async () => {
    let logged: unknown = null;
    const slot = () => ({
      periodId: 'pd1',
      periodLabel: 'Period 1',
      startsAt: '08:30:00',
      subjectId: 'sci',
      subjectName: 'Science',
      teacher: 'Ravi',
      logged,
    });
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/homework')) return { body: [] };
      if (url.includes('/lesson-log/slots')) return { body: [slot()] };
      if (url.includes('/lesson-log/plans'))
        return { body: [{ id: 'lp1', title: 'Seed plan', unitTitle: 'Plants' }] };
      if (url.endsWith('/lesson-log') && init.method === 'PUT') {
        logged = { id: 'l1', summary: 'Parts of a seed' };
        return { body: logged };
      }
      if (url.includes('/lesson-log')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<LearningPage me={teacher} campuses={campuses} selectedCampusId="n" />);
    await user.selectOptions(await screen.findByLabelText('Class'), 's5a');
    await user.click(await screen.findByRole('button', { name: 'Log Science, Period 1' }));
    const save = screen.getByRole('button', { name: 'Save lesson' });
    expect(save).toBeDisabled();
    await user.type(screen.getByLabelText(/What was taught/), 'Parts of a seed');
    await user.selectOptions(await screen.findByLabelText(/Lesson plan used/), 'lp1');
    await user.click(save);
    expect(await screen.findByText('Taught: Parts of a seed')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Correct Science, Period 1' })).toBeInTheDocument();
    const put = calls.find((c) => c.init.method === 'PUT')!;
    expect(JSON.parse(String(put.init.body))).toMatchObject({
      subjectId: 'sci',
      periodId: 'pd1',
      lessonPlanId: 'lp1',
      summary: 'Parts of a seed',
    });
  });

  it('lays the syllabus out by term and lets an administrator schedule a unit', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/homework')) return { body: [] };
      if (url.includes('/scheme?')) {
        return {
          body: {
            terms: [
              {
                termId: 't1',
                label: 'Term 1',
                startsOn: '2026-04-01',
                endsOn: '2026-09-30',
                units: [
                  {
                    id: 'u1',
                    ordinal: 1,
                    title: 'Plants and seeds',
                    plannedPeriods: 8,
                    planPeriods: 3,
                    boardRef: 'NCERT Science 6, Ch 7',
                  },
                ],
                plannedPeriods: 8,
              },
            ],
            unscheduled: [
              {
                id: 'u2',
                ordinal: 2,
                title: 'Water cycle',
                plannedPeriods: null,
                planPeriods: 0,
                boardRef: null,
              },
            ],
          },
        };
      }
      if (url.endsWith('/schedule') && init.method === 'POST') return { body: {} };
      if (url.includes('/coverage?')) return { body: coverage(false) };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<LearningPage me={base} campuses={campuses} selectedCampusId="n" />);
    await user.selectOptions(await screen.findByLabelText('Class'), 's5a');
    await user.selectOptions((await screen.findAllByLabelText('Subject'))[1]!, 'sci');
    expect(await screen.findByText(/8 periods planned, lesson plans cover 3/)).toBeInTheDocument();
    expect(screen.getByText(/\(NCERT Science 6, Ch 7\)/)).toBeInTheDocument();
    expect(screen.getByText('Not in a term yet', { selector: 'h4' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Schedule Water cycle' }));
    await user.selectOptions(screen.getByLabelText('Term'), 't1');
    await user.type(screen.getByLabelText('Periods planned'), '6');
    await user.type(screen.getByLabelText('Board reference'), 'CBSE Science 6, Unit 2');
    await user.click(screen.getByRole('button', { name: 'Save schedule' }));
    const post = calls.find((c) => c.url.endsWith('/u2/schedule'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      termId: 't1',
      plannedPeriods: 6,
      boardRef: 'CBSE Science 6, Unit 2',
    });
  });
});

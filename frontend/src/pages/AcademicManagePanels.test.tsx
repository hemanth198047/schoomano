import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { AcademicStructure } from '../api/types';
import { renderWithApp, stubFetch } from '../test/render';
import { AddPanel, Confirmable, GradeScalePanel, RolloverCommit, YearActions } from './AcademicManage';

const data: AcademicStructure = {
  campusId: 'n',
  campusName: 'North',
  years: [],
  year: { id: 'y1', label: '2026-27', startsOn: '2026-04-01', endsOn: '2027-03-31', status: 'ACTIVE' },
  calendar: [],
  programmes: [
    {
      id: 'p1',
      code: 'CBSE',
      name: 'CBSE K-12',
      board: 'CBSE',
      boardDetail: null,
      grades: [{ id: 'g5', code: 'G5', name: 'Grade 5', ordinal: 5 }],
      subjects: [],
      terms: [],
    },
  ],
} as unknown as AcademicStructure;

describe('AcademicManage panels', () => {
  it('checks each kind of addition before sending and shows what the server refused', async () => {
    let refuse = true;
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/programmes/p1/grades') && init.method === 'POST') {
        if (refuse) {
          refuse = false;
          return {
            status: 409,
            body: { code: 'grade_exists', detail: 'That grade code is already used.', problems: [] },
          };
        }
        return { status: 201, body: {} };
      }
      if (url.endsWith('/academic-years/y1/sections') && init.method === 'POST')
        return { status: 201, body: {} };
      if (url.endsWith('/academic-years') && init.method === 'POST') return { status: 201, body: {} };
      if (url.endsWith('/calendar-events') && init.method === 'POST') return { status: 201, body: {} };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const changed = vi.fn();
    const user = userEvent.setup();
    renderWithApp(<AddPanel data={data} onChanged={changed} />);
    const submit = () => user.click(screen.getByRole('button', { name: /^Add|^Create/ }));
    // A holiday needs a title and both days, and the last day cannot come first.
    await submit();
    expect(screen.getByText('Say what the day is, for example "Pongal".')).toBeInTheDocument();
    await user.type(screen.getByLabelText(/^Title/), 'Pongal');
    await user.type(screen.getByLabelText(/^First day/), '2027-01-15');
    await user.type(screen.getByLabelText(/^Last day/), '2027-01-14');
    await submit();
    expect(screen.getByText('The last day must be on or after the first day.')).toBeInTheDocument();
    await user.clear(screen.getByLabelText(/^Last day/));
    await user.type(screen.getByLabelText(/^Last day/), '2027-01-16');
    await submit();
    expect(await screen.findByText(/Added Pongal/)).toBeInTheDocument();
    expect(changed).toHaveBeenCalledTimes(1);

    // A grade needs a code in capitals and a whole-number order.
    await user.selectOptions(screen.getByLabelText('What to add'), 'grade');
    await user.type(screen.getByLabelText(/^Code/), 'g6');
    await user.type(screen.getByLabelText(/^Name/), 'Grade 6');
    await user.type(screen.getByLabelText(/^Order/), 'six');
    await submit();
    expect(screen.getByText('Use capital letters, digits and hyphens only.')).toBeInTheDocument();
    expect(screen.getByText(/whole number/)).toBeInTheDocument();
    await user.clear(screen.getByLabelText(/^Code/));
    await user.type(screen.getByLabelText(/^Code/), 'G6');
    await user.clear(screen.getByLabelText(/^Order/));
    await user.type(screen.getByLabelText(/^Order/), '6');
    await submit();
    expect(await screen.findByText('That grade code is already used.')).toBeInTheDocument();
    await submit();
    expect(await screen.findByText('Added Grade 6.')).toBeInTheDocument();
    const grades = calls.filter((c) => c.url.endsWith('/programmes/p1/grades'));
    expect(JSON.parse(String(grades[1]!.init.body))).toEqual({ code: 'G6', name: 'Grade 6', ordinal: 6 });

    // A section needs a grade and a letter; the letter goes up in capitals.
    await user.selectOptions(screen.getByLabelText('What to add'), 'section');
    await submit();
    expect(screen.getByText('Choose the grade.')).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText(/^Grade/), 'g5');
    await user.type(screen.getByLabelText(/^Section letter/), 'c');
    await user.type(screen.getByLabelText(/^Capacity \(optional\)/), '40');
    await submit();
    expect(await screen.findByText('Added section C.')).toBeInTheDocument();
    const sec = calls.find((c) => c.url.endsWith('/sections'))!;
    expect(JSON.parse(String(sec.init.body))).toEqual({ gradeId: 'g5', code: 'C', capacity: 40 });

    // A new academic year is created as planned.
    await user.selectOptions(screen.getByLabelText('What to add'), 'year');
    await user.type(screen.getByLabelText(/^Year name/), '2027-28');
    await user.type(screen.getByLabelText(/^First day/), '2027-04-01');
    await user.type(screen.getByLabelText(/^Last day/), '2028-03-31');
    await submit();
    expect(await screen.findByText('Created 2027-28 as a planned year.')).toBeInTheDocument();
  });

  it('makes a planned year active only when asked, and asks twice before a rollover', async () => {
    stubFetch((url, init) => {
      if (url.endsWith('/activate') && init.method === 'POST') return { body: {} };
      if (url.endsWith('/rollover') && init.method === 'POST')
        return {
          body: {
            yearId: 'y2',
            label: '2027-28',
            startsOn: '',
            endsOn: '',
            termsCreated: 2,
            sectionsCreated: 10,
            studentsPlaced: 300,
            studentsUnplaced: 4,
            studentsCompleted: 50,
          },
        };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const changed = vi.fn();
    const done = vi.fn();
    const user = userEvent.setup();
    const active = renderWithApp(
      <YearActions year={{ ...data.year!, status: 'ACTIVE' }} onChanged={changed} />,
    );
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
    active.unmount();
    const planned = renderWithApp(
      <YearActions year={{ ...data.year!, status: 'PLANNED' }} onChanged={changed} />,
    );
    await user.click(screen.getByRole('button', { name: 'Make 2026-27 the active year' }));
    expect(await screen.findByText('2026-27 is now active.')).toBeInTheDocument();
    expect(changed).toHaveBeenCalled();

    planned.unmount();
    renderWithApp(<RolloverCommit yearId="y1" label="2027-28" onDone={done} />);
    await user.click(screen.getByRole('button', { name: 'Create 2027-28' }));
    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(done).not.toHaveBeenCalled();
    await user.click(screen.getByRole('button', { name: 'Create 2027-28' }));
    await user.click(screen.getByRole('button', { name: 'Yes, create 2027-28' }));
    expect(await screen.findByText(/300 students placed, 4 to place, 50 completed/)).toBeInTheDocument();
    expect(done).toHaveBeenCalled();
  });

  it('keeps the old grade scale until the new one is valid, scheduled in the future and explained', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/config/assessment.grade_scale?'))
        return {
          body: {
            value: {
              bands: [
                { grade: 'A', minPercent: 50 },
                { grade: 'B', minPercent: 0 },
              ],
            },
          },
        };
      if (url.endsWith('/drafts') && init.method === 'POST')
        return { body: { id: 'd1', effectiveFrom: '2099-01-01T00:00:00Z' } };
      if (url.endsWith('/drafts/d1/publish') && init.method === 'POST')
        return { body: { id: 'd1', effectiveFrom: '2099-01-01T00:00:00Z' } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<GradeScalePanel programme={data.programmes[0]!} />);
    expect(await screen.findByText('A from 50% · B from 0%')).toBeInTheDocument();
    await user.click(screen.getByText('Grade scale'));
    await user.click(screen.getByRole('button', { name: 'Schedule new scale' }));
    expect(screen.getByText('Choose when the new scale takes effect.')).toBeInTheDocument();
    expect(screen.getByText(/Explain the change/)).toBeInTheDocument();
    await user.type(screen.getByLabelText(/New scale/), 'A 60\nB 0');
    await user.type(screen.getByLabelText(/Takes effect from/), '2020-01-01T09:00');
    await user.type(screen.getByLabelText(/Reason for the change/), 'Board update');
    await user.click(screen.getByRole('button', { name: 'Schedule new scale' }));
    expect(screen.getByText('Choose a date and time in the future.')).toBeInTheDocument();
    expect(calls.some((c) => c.url.endsWith('/drafts'))).toBe(false);
    await user.clear(screen.getByLabelText(/Takes effect from/));
    await user.type(screen.getByLabelText(/Takes effect from/), '2099-01-01T09:00');
    await user.click(screen.getByRole('button', { name: 'Schedule new scale' }));
    expect(await screen.findByText(/New scale published/)).toBeInTheDocument();
    expect(calls.some((c) => c.url.endsWith('/drafts/d1/publish'))).toBe(true);
  });

  it('asks before it does what cannot be undone', async () => {
    const go = vi.fn();
    const user = userEvent.setup();
    renderWithApp(
      <Confirmable label="Yes, remove" ariaLabel="Remove Term 1" onConfirm={go}>
        Remove
      </Confirmable>,
    );
    await user.click(screen.getByRole('button', { name: 'Remove Term 1' }));
    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(go).not.toHaveBeenCalled();
    await user.click(screen.getByRole('button', { name: 'Remove Term 1' }));
    await user.click(screen.getByRole('button', { name: 'Yes, remove' }));
    expect(go).toHaveBeenCalledTimes(1);
  });
});

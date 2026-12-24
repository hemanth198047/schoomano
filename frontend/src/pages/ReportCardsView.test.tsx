import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Me } from '../api/types';
import { renderWithApp, stubFetch } from '../test/render';
import { AssessmentPage } from './AssessmentPage';

const guardian: Me = {
  personId: 'g1',
  displayName: 'Meera',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [],
  children: [
    { studentId: 's1', displayName: 'Anaya', schoolRef: 'A1', capabilities: ['VIEW_ACADEMIC'] },
    { studentId: 's2', displayName: 'Vivaan', schoolRef: 'A2', capabilities: ['VIEW_ATTENDANCE'] },
  ],
  policyVersion: 'test',
};

describe('report cards for a guardian', () => {
  it('shows the published card with co-scholastic grades and a print button', async () => {
    stubFetch(() => ({
      body: [
        {
          id: 'c1',
          termId: 't1',
          termLabel: 'Term 1',
          sectionLabel: 'Grade 5 A',
          revision: 2,
          revisionReason: 'Corrected an English mark',
          subjects: [{ subjectId: 'm', name: 'Mathematics', percent: 82.5, grade: 'A', assessments: 3 }],
          overallPercent: 82.5,
          overallGrade: 'A',
          gradeScale: {},
          publishedAt: '2026-12-10T05:00:00Z',
          classAverage: 61.2,
          teacherComment: 'Steady work.',
          coScholastic: { ART: 'A', DISCIPLINE: 'B' },
        },
      ],
    }));
    renderWithApp(<AssessmentPage me={guardian} campuses={[]} selectedCampusId={null} />);
    expect(await screen.findByRole('article', { name: 'Report card, Term 1' })).toBeInTheDocument();
    expect(screen.getByText('Mathematics')).toBeInTheDocument();
    expect(screen.getByText('Art: A')).toBeInTheDocument();
    expect(screen.getByText('Discipline: B')).toBeInTheDocument();
    expect(screen.getByText(/revision 2 \(Corrected an English mark\)/)).toBeInTheDocument();
    expect(screen.getByText('Class teacher: Steady work.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Print or save as PDF, Term 1' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Download PDF file, Term 1' })).toBeInTheDocument();
    // Only a child the guardian may see academics for is offered.
    expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
  });
});

describe('report cards for a guardian, other cases', () => {
  const twoKids: Me = {
    ...guardian,
    children: [
      { studentId: 's1', displayName: 'Anaya', schoolRef: 'A1', capabilities: ['VIEW_ACADEMIC'] },
      { studentId: 's2', displayName: 'Vivaan', schoolRef: 'A2', capabilities: ['VIEW_ACADEMIC'] },
    ],
  };
  const card = (id: string, term: string) => ({
    id,
    termId: 't1',
    termLabel: term,
    sectionLabel: 'Grade 5 A',
    revision: 1,
    revisionReason: null,
    subjects: [{ subjectId: 'm', name: 'Mathematics', percent: 70, grade: 'B', assessments: 2 }],
    overallPercent: 70,
    overallGrade: 'B',
    gradeScale: {},
    publishedAt: '2026-12-10T05:00:00Z',
    classAverage: null,
    teacherComment: null,
    coScholastic: null,
  });

  it('switches child and asks the server for that child only', async () => {
    const calls = stubFetch((url) => ({
      body: url.includes('/students/s2/') ? [card('c2', 'Term 2')] : [card('c1', 'Term 1')],
    }));
    renderWithApp(<AssessmentPage me={twoKids} campuses={[]} selectedCampusId={null} />);
    expect(await screen.findByRole('article', { name: 'Report card, Term 1' })).toBeInTheDocument();
    await userEvent.selectOptions(screen.getByLabelText('Child'), 's2');
    expect(await screen.findByRole('article', { name: 'Report card, Term 2' })).toBeInTheDocument();
    expect(calls.some((c) => c.url.includes('/students/s2/report-cards'))).toBe(true);
    expect(screen.queryByText('Class average')).toBeNull();
  });

  it('says so when nothing is published and when the list cannot be loaded', async () => {
    stubFetch(() => ({ body: [] }));
    const first = renderWithApp(<AssessmentPage me={guardian} campuses={[]} selectedCampusId={null} />);
    expect(await screen.findByText('No report cards yet')).toBeInTheDocument();
    first.unmount();
    stubFetch(() => ({ status: 500, body: { code: 'internal_error', detail: 'Something failed.' } }));
    renderWithApp(<AssessmentPage me={guardian} campuses={[]} selectedCampusId={null} />);
    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });

  it('tells the guardian when the PDF could not be made', async () => {
    stubFetch((url) =>
      url.endsWith('/card.pdf')
        ? { status: 500, body: { code: 'internal_error', detail: 'x' } }
        : { body: [card('c1', 'Term 1')] },
    );
    renderWithApp(<AssessmentPage me={guardian} campuses={[]} selectedCampusId={null} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Download PDF file, Term 1' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('The PDF could not be made');
  });
});

import { screen } from '@testing-library/react';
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

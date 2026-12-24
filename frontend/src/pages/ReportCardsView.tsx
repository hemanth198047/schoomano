import { useState } from 'react';
import { apiBlob } from '../api/client';
import type { Me } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { formatDay } from '../lib/format';

export const AREA_LABEL: Record<string, string> = {
  ART: 'Art',
  PHYSICAL_EDUCATION: 'Physical education',
  WORK_EDUCATION: 'Work education',
  DISCIPLINE: 'Discipline',
};

interface Card {
  id: string;
  termLabel: string;
  sectionLabel: string;
  revision: number;
  revisionReason: string | null;
  subjects: { subjectId: string; name: string; percent: number; grade: string; assessments: number }[];
  overallPercent: number;
  overallGrade: string;
  publishedAt: string;
  classAverage: number | null;
  teacherComment: string | null;
  coScholastic: Record<string, string> | null;
}

/** M09: a guardian's own view of their child's published report cards, with a print or save-as-PDF button. */
export function ChildReportCards({ me }: { me: Me }) {
  const session = useApiSession();
  const [problem, setProblem] = useState<string | null>(null);
  async function download(c: Card) {
    setProblem(null);
    try {
      const blob = await apiBlob(session, `/api/v1/report-cards/${c.id}/card.pdf`);
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = `report-card-${c.termLabel}.pdf`;
      link.click();
      URL.revokeObjectURL(url);
    } catch {
      setProblem('The PDF could not be made. Try again.');
    }
  }
  const kids = me.children.filter((c) => c.capabilities.includes('VIEW_ACADEMIC'));
  const [chosen, setChosen] = useState(kids[0]?.studentId ?? '');
  const [cards] = useApiResource<Card[]>(chosen ? `/api/v1/students/${chosen}/report-cards` : null);
  if (kids.length === 0) {
    return (
      <EmptyState title="Nothing to show">
        <p>You do not have access to academic records for any child. Ask the school office.</p>
      </EmptyState>
    );
  }
  return (
    <>
      {kids.length > 1 && (
        <Field label="Child">
          {(p) => (
            <select {...p} value={chosen} onChange={(e) => setChosen(e.target.value)}>
              {kids.map((k) => (
                <option key={k.studentId} value={k.studentId}>
                  {k.displayName}
                </option>
              ))}
            </select>
          )}
        </Field>
      )}
      {cards.status === 'loading' && <LoadingState label="Loading report cards" />}
      {cards.status === 'error' && <ErrorState error={cards.error} />}
      {cards.status === 'ready' && cards.data.length === 0 && (
        <EmptyState title="No report cards yet">
          <p>Report cards appear here when the school publishes them.</p>
        </EmptyState>
      )}
      {cards.status === 'ready' &&
        cards.data.map((c) => (
          <article key={c.id} className="section report-card" aria-label={`Report card, ${c.termLabel}`}>
            <h2 className="section__title">{`${c.termLabel} · ${c.sectionLabel}`}</h2>
            <p className="muted">
              {`Published ${formatDay(c.publishedAt.slice(0, 10))}${c.revision > 1 ? `, revision ${c.revision}${c.revisionReason ? ` (${c.revisionReason})` : ''}` : ''}`}
            </p>
            <table>
              <caption className="visually-hidden">{`Marks, ${c.termLabel}`}</caption>
              <thead>
                <tr>
                  <th scope="col">Subject</th>
                  <th scope="col">Percent</th>
                  <th scope="col">Grade</th>
                </tr>
              </thead>
              <tbody>
                {c.subjects.map((s) => (
                  <tr key={s.subjectId}>
                    <th scope="row">{s.name}</th>
                    <td>{`${s.percent.toFixed(1)}%`}</td>
                    <td>{s.grade}</td>
                  </tr>
                ))}
              </tbody>
              <tfoot>
                <tr>
                  <th scope="row">Overall</th>
                  <td>{`${c.overallPercent.toFixed(1)}%`}</td>
                  <td>{c.overallGrade}</td>
                </tr>
              </tfoot>
            </table>
            {c.classAverage !== null && <p>{`Class average ${c.classAverage.toFixed(1)}%`}</p>}
            {c.coScholastic && Object.keys(c.coScholastic).length > 0 && (
              <>
                <h3>Co-scholastic</h3>
                <ul className="list">
                  {Object.entries(c.coScholastic).map(([area, grade]) => (
                    <li key={area} className="list__item">{`${AREA_LABEL[area] ?? area}: ${grade}`}</li>
                  ))}
                </ul>
              </>
            )}
            {c.teacherComment && <p>{`Class teacher: ${c.teacherComment}`}</p>}
            <p className="no-print">
              <Button variant="secondary" onClick={() => window.print()}>
                {`Print or save as PDF, ${c.termLabel}`}
              </Button>{' '}
              <Button variant="quiet" onClick={() => void download(c)}>
                {`Download PDF file, ${c.termLabel}`}
              </Button>
            </p>
          </article>
        ))}
      {problem && <p role="alert">{problem}</p>}
    </>
  );
}

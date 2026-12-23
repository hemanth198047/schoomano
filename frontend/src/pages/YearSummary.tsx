import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { AnnualSummary, TermWeight } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';

/** B158: how much each term counts towards the year, and the year's percentage for each child once every term is ready. */
export function YearSummary({
  sectionId,
  yearId,
  programmeId,
  canSetWeights,
}: {
  sectionId: string;
  yearId: string;
  programmeId: string;
  canSetWeights: boolean;
}) {
  const session = useApiSession();
  const weightsUrl = `/api/v1/academic-years/${yearId}/programmes/${programmeId}/term-weights`;
  const [weights, reloadWeights] = useApiResource<TermWeight[]>(weightsUrl);
  const [summary, reloadSummary] = useApiResource<AnnualSummary>(
    `/api/v1/sections/${sectionId}/annual-summary`,
  );
  const [draft, setDraft] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const [note, setNote] = useState<string | null>(null);

  async function save() {
    if (weights.status !== 'ready') return;
    setError(null);
    setNote(null);
    const body = {
      weights: weights.data.map((w) => ({
        termId: w.termId,
        weightPercent: Number(draft[w.termId] ?? w.weightPercent),
      })),
    };
    try {
      await apiRequest(session, weightsUrl, { method: 'PUT', body });
      setNote('Weights saved.');
      setDraft({});
      reloadWeights();
      reloadSummary();
    } catch (e) {
      setError(e instanceof ApiError ? e.detail : 'The weights could not be saved.');
    }
  }

  return (
    <section aria-labelledby="year-h">
      <h2 id="year-h">The year</h2>
      {weights.status === 'loading' && <LoadingState label="Loading term weights" />}
      {weights.status === 'error' && <ErrorState error={weights.error} onRetry={reloadWeights} />}
      {weights.status === 'ready' && (
        <div className="form form--inline" role="group" aria-label="Term weights">
          {weights.data.map((w) => (
            <Field key={w.termId} label={`Weight of ${w.label} (percent)`}>
              {(p) => (
                <input
                  {...p}
                  inputMode="numeric"
                  disabled={!canSetWeights}
                  value={draft[w.termId] ?? (w.weightPercent ? String(w.weightPercent) : '')}
                  onChange={(e) => setDraft({ ...draft, [w.termId]: e.target.value })}
                />
              )}
            </Field>
          ))}
          {canSetWeights && <Button onClick={() => void save()}>Save term weights</Button>}
        </div>
      )}
      {error && <p role="alert">{error}</p>}
      {note && <p role="status">{note}</p>}
      {summary.status === 'ready' && !summary.data.ready && (
        <ul className="plain-list" aria-label="Why the year is not ready">
          {summary.data.blockers.map((b) => (
            <li key={b}>{b}</li>
          ))}
        </ul>
      )}
      {summary.status === 'ready' && summary.data.ready && (
        <table>
          <caption className="sr-only">Year percentage by child</caption>
          <thead>
            <tr>
              <th scope="col">Rank</th>
              <th scope="col">Child</th>
              <th scope="col">Year percentage</th>
              <th scope="col">Grade</th>
            </tr>
          </thead>
          <tbody>
            {summary.data.students.map((s) => (
              <tr key={s.studentId}>
                <td>{s.rank}</td>
                <th scope="row">{s.name}</th>
                <td>
                  {s.overallPercent}% ({s.terms.map((t) => `${t.label} ${t.percent}%`).join(', ')})
                </td>
                <td>{s.grade}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}

import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { Scheme, SchemeUnit } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** One subject's year by term: which units fall in which term, with planned periods set against what lesson plans cover. */
export function SchemeOfWork({
  gradeId,
  subjectId,
  canEdit,
}: {
  gradeId: string;
  subjectId: string;
  canEdit: boolean;
}) {
  const session = useApiSession();
  const [scheme, reload] = useApiResource<Scheme>(
    `/api/v1/grade-levels/${gradeId}/scheme?subjectId=${subjectId}`,
  );
  const [editing, setEditing] = useState<string | null>(null);
  const [term, setTerm] = useState('');
  const [periods, setPeriods] = useState('');
  const [boardRef, setBoardRef] = useState('');
  const [error, setError] = useState<string | null>(null);

  async function save(unit: SchemeUnit) {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/curriculum-units/${unit.id}/schedule`, {
        method: 'POST',
        body: {
          termId: term || undefined,
          plannedPeriods: periods ? Number(periods) : undefined,
          boardRef: boardRef.trim() || undefined,
        },
      });
      setEditing(null);
      reload();
    } catch (e) {
      setError(message(e));
    }
  }

  if (scheme.status === 'loading') return <LoadingState label="Loading scheme of work" />;
  if (scheme.status === 'error') return <ErrorState error={scheme.error} onRetry={reload} />;
  const { terms, unscheduled } = scheme.data;
  if (terms.every((t) => t.units.length === 0) && unscheduled.length === 0) return null;

  const row = (u: SchemeUnit, currentTerm: string) => (
    <li key={u.id}>
      {u.ordinal}. {u.title}
      {u.boardRef ? ` (${u.boardRef})` : ''}{' '}
      <span className="muted">
        {u.plannedPeriods ? `${u.plannedPeriods} periods planned` : 'periods not planned'}
        {u.planPeriods > 0 ? `, lesson plans cover ${u.planPeriods}` : ''}
      </span>{' '}
      {canEdit && (
        <Button
          variant="quiet"
          onClick={() => {
            setEditing(editing === u.id ? null : u.id);
            setTerm(currentTerm);
            setPeriods(u.plannedPeriods ? String(u.plannedPeriods) : '');
            setBoardRef(u.boardRef ?? '');
          }}
        >{`Schedule ${u.title}`}</Button>
      )}
      {editing === u.id && (
        <div className="form form--inline">
          <Field label="Term">
            {(p) => (
              <select {...p} value={term} onChange={(e) => setTerm(e.target.value)}>
                <option value="">Not in a term yet</option>
                {terms.map((t) => (
                  <option key={t.termId} value={t.termId}>
                    {t.label}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="Periods planned">
            {(p) => (
              <input
                {...p}
                type="number"
                min={1}
                max={100}
                value={periods}
                onChange={(e) => setPeriods(e.target.value)}
              />
            )}
          </Field>
          <Field label="Board reference">
            {(p) => (
              <input {...p} value={boardRef} maxLength={120} onChange={(e) => setBoardRef(e.target.value)} />
            )}
          </Field>
          <Button onClick={() => void save(u)}>Save schedule</Button>
        </div>
      )}
    </li>
  );

  return (
    <section aria-labelledby="scheme-h">
      <h3 id="scheme-h">Scheme of work</h3>
      {error && <p role="alert">{error}</p>}
      {terms
        .filter((t) => t.units.length > 0)
        .map((t) => (
          <div key={t.termId}>
            <h4>
              {t.label} <span className="muted">{t.plannedPeriods} periods planned</span>
            </h4>
            <ul className="plain-list">{t.units.map((u) => row(u, t.termId))}</ul>
          </div>
        ))}
      {unscheduled.length > 0 && (
        <div>
          <h4>Not in a term yet</h4>
          <ul className="plain-list">{unscheduled.map((u) => row(u, ''))}</ul>
        </div>
      )}
    </section>
  );
}

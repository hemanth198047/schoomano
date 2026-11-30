import { useState } from 'react';
import { ApiError, apiBlob, apiRequest } from '../api/client';
import type { LessonPlan, LessonPlanFile, Me } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

interface Draft {
  title: string;
  objectives: string;
  activities: string;
  resources: string;
  periods: string;
}
const EMPTY: Draft = { title: '', objectives: '', activities: '', resources: '', periods: '1' };

/** Teachers' plans for one syllabus unit. Colleagues read each other's; only the author revises or removes. */
export function LessonPlans({ me, unitId, canWrite }: { me: Me; unitId: string; canWrite: boolean }) {
  const session = useApiSession();
  const [list, reload] = useApiResource<LessonPlan[]>(`/api/v1/curriculum-units/${unitId}/lesson-plans`);
  const [draft, setDraft] = useState<Draft>(EMPTY);
  const [editing, setEditing] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const periods = Number(draft.periods);
  const valid =
    draft.title.trim().length >= 2 &&
    draft.objectives.trim().length >= 5 &&
    Number.isInteger(periods) &&
    periods >= 1 &&
    periods <= 20;

  async function save() {
    setError(null);
    try {
      await apiRequest(
        session,
        editing ? `/api/v1/lesson-plans/${editing}` : `/api/v1/curriculum-units/${unitId}/lesson-plans`,
        {
          method: editing ? 'PUT' : 'POST',
          body: {
            title: draft.title.trim(),
            objectives: draft.objectives.trim(),
            activities: draft.activities.trim() || undefined,
            resources: draft.resources.trim() || undefined,
            periods,
          },
        },
      );
      setDraft(EMPTY);
      setEditing(null);
      reload();
    } catch (e) {
      setError(message(e));
    }
  }

  async function remove(id: string) {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/lesson-plans/${id}`, { method: 'DELETE' });
      reload();
    } catch (e) {
      setError(message(e));
    }
  }

  async function attach(plan: LessonPlan, file: File) {
    setError(null);
    try {
      const form = new FormData();
      form.append('file', file);
      await apiRequest(session, `/api/v1/lesson-plans/${plan.id}/files`, { method: 'POST', form });
      reload();
    } catch (e) {
      setError(message(e));
    }
  }

  async function download(plan: LessonPlan, f: LessonPlanFile) {
    setError(null);
    try {
      const blob = await apiBlob(session, `/api/v1/lesson-plans/${plan.id}/files/${f.id}`);
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = f.fileName;
      link.click();
      URL.revokeObjectURL(url);
    } catch (e) {
      setError(message(e));
    }
  }

  async function removeFile(plan: LessonPlan, f: LessonPlanFile) {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/lesson-plans/${plan.id}/files/${f.id}`, { method: 'DELETE' });
      reload();
    } catch (e) {
      setError(message(e));
    }
  }

  const set = (k: keyof Draft) => (e: { target: { value: string } }) =>
    setDraft((d) => ({ ...d, [k]: e.target.value }));

  return (
    <div>
      <h4>Lesson plans</h4>
      {list.status === 'loading' && <LoadingState label="Loading plans" />}
      {list.status === 'error' && <ErrorState error={list.error} onRetry={reload} />}
      {list.status === 'ready' &&
        (list.data.length === 0 ? (
          <p className="muted">No plans yet.</p>
        ) : (
          <ul className="plain-list" aria-label="Lesson plans">
            {list.data.map((p) => (
              <li key={p.id}>
                <p>
                  <strong>{p.title}</strong>{' '}
                  <span className="muted">
                    {p.periods} {p.periods === 1 ? 'period' : 'periods'}, by {p.author}
                  </span>
                </p>
                <p>{p.objectives}</p>
                {p.activities && <p>Activities: {p.activities}</p>}
                {p.resources && <p>Resources: {p.resources}</p>}
                {p.files.length > 0 && (
                  <ul className="plain-list" aria-label={`Files on ${p.title}`}>
                    {p.files.map((f) => (
                      <li key={f.id}>
                        <Button variant="quiet" onClick={() => void download(p, f)}>
                          {`Download ${f.fileName}`}
                        </Button>
                        {p.authorId === me.personId && (
                          <Button variant="quiet" onClick={() => void removeFile(p, f)}>
                            {`Remove file ${f.fileName}`}
                          </Button>
                        )}
                      </li>
                    ))}
                  </ul>
                )}
                {p.authorId === me.personId && p.files.length < 5 && (
                  <Field label={`Attach a file to ${p.title}`} hint="PDF, PNG or JPEG, up to 5 MB">
                    {(f) => (
                      <input
                        {...f}
                        type="file"
                        accept="application/pdf,image/png,image/jpeg"
                        onChange={(ev) => {
                          const file = ev.target.files?.[0];
                          ev.target.value = '';
                          if (file) void attach(p, file);
                        }}
                      />
                    )}
                  </Field>
                )}
                {p.authorId === me.personId && (
                  <p className="form__actions">
                    <Button
                      variant="quiet"
                      onClick={() => {
                        setEditing(p.id);
                        setDraft({
                          title: p.title,
                          objectives: p.objectives,
                          activities: p.activities ?? '',
                          resources: p.resources ?? '',
                          periods: String(p.periods),
                        });
                      }}
                    >{`Edit plan ${p.title}`}</Button>{' '}
                    <Button
                      variant="quiet"
                      onClick={() => void remove(p.id)}
                    >{`Remove plan ${p.title}`}</Button>
                  </p>
                )}
              </li>
            ))}
          </ul>
        ))}
      {error && <p role="alert">{error}</p>}
      {canWrite && (
        <div className="form">
          <Field label="Plan title">
            {(p) => <input {...p} value={draft.title} maxLength={120} onChange={set('title')} />}
          </Field>
          <Field label="Objectives" hint="What children will be able to do (5 to 1000 characters)">
            {(p) => (
              <textarea
                {...p}
                rows={2}
                value={draft.objectives}
                maxLength={1000}
                onChange={set('objectives')}
              />
            )}
          </Field>
          <Field label="Activities" hint="Optional">
            {(p) => (
              <textarea
                {...p}
                rows={3}
                value={draft.activities}
                maxLength={3000}
                onChange={set('activities')}
              />
            )}
          </Field>
          <Field label="Resources" hint="Optional: books, pages, links">
            {(p) => <input {...p} value={draft.resources} maxLength={1000} onChange={set('resources')} />}
          </Field>
          <Field label="Periods needed">
            {(p) => (
              <input {...p} type="number" min={1} max={20} value={draft.periods} onChange={set('periods')} />
            )}
          </Field>
          <p className="form__actions">
            <Button variant="primary" disabled={!valid} onClick={() => void save()}>
              {editing ? 'Save plan' : 'Add plan'}
            </Button>{' '}
            {editing && (
              <Button
                variant="quiet"
                onClick={() => {
                  setEditing(null);
                  setDraft(EMPTY);
                }}
              >
                Cancel editing
              </Button>
            )}
          </p>
        </div>
      )}
    </div>
  );
}

import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { AcademicStructure, Campus, LibraryItem, LibraryLoan, Me } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { PageHeader } from '../components/PageHeader';
import { StudentFinder } from '../components/StudentFinder';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { formatDate } from '../lib/format';

const has = (me: Me, ...keys: string[]) => me.roles.some((r) => keys.includes(r.roleKey));
export const canManageLibrary = (me: Me) => has(me, 'librarian', 'campus_admin', 'group_admin');
export const canSeeLibrary = (me: Me) => canManageLibrary(me) || has(me, 'teacher', 'principal');
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

export function LibraryPage({
  me,
  campuses,
  selectedCampusId,
}: {
  me: Me;
  campuses: Campus[];
  selectedCampusId: string | null;
}) {
  const [chosenCampus, setChosenCampus] = useState<string | null>(null);
  const campusId = selectedCampusId ?? chosenCampus ?? campuses[0]?.id ?? null;
  return (
    <>
      <PageHeader title="Library" lead="The campus catalogue, who has which book, and what is overdue." />
      {!canSeeLibrary(me) ? (
        <EmptyState title="Not available">
          <p>The library is run by the librarian and the campus office.</p>
        </EmptyState>
      ) : (
        <>
          {selectedCampusId === null && campuses.length > 1 && (
            <div className="form form--inline">
              <Field label="Campus">
                {(p) => (
                  <select {...p} value={campusId ?? ''} onChange={(e) => setChosenCampus(e.target.value)}>
                    {campuses.map((c) => (
                      <option key={c.id} value={c.id}>
                        {c.name}
                      </option>
                    ))}
                  </select>
                )}
              </Field>
            </div>
          )}
          {campusId === null ? (
            <EmptyState title="No campus yet" />
          ) : (
            <Body key={campusId} me={me} campusId={campusId} />
          )}
        </>
      )}
    </>
  );
}

function Body({ me, campusId }: { me: Me; campusId: string }) {
  const session = useApiSession();
  const manage = canManageLibrary(me);
  const [q, setQ] = useState('');
  const [items, reloadItems] = useApiResource<LibraryItem[]>(`/api/v1/campuses/${campusId}/library/items`);
  const [loans, reloadLoans] = useApiResource<LibraryLoan[]>(`/api/v1/campuses/${campusId}/library/loans`);
  const [structure] = useApiResource<AcademicStructure>(
    manage ? `/api/v1/campuses/${campusId}/academic-structure` : null,
  );
  const [lending, setLending] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [form, setForm] = useState({ title: '', author: '', category: '', copies: '1' });
  const yearId = structure.status === 'ready' ? (structure.data.year?.id ?? null) : null;

  function reload() {
    reloadItems();
    reloadLoans();
  }
  async function act(fn: () => Promise<unknown>): Promise<boolean> {
    setError(null);
    try {
      await fn();
      reload();
      return true;
    } catch (e) {
      setError(message(e));
      return false;
    }
  }
  const add = () =>
    act(async () => {
      await apiRequest(session, `/api/v1/campuses/${campusId}/library/items`, {
        method: 'POST',
        body: {
          title: form.title.trim(),
          author: form.author.trim(),
          category: form.category.trim(),
          copies: Number(form.copies),
        },
      });
      setForm({ title: '', author: '', category: '', copies: '1' });
    });
  const shown =
    items.status === 'ready'
      ? items.data.filter((i) =>
          `${i.title} ${i.author ?? ''}`.toLowerCase().includes(q.trim().toLowerCase()),
        )
      : [];

  return (
    <>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      <section aria-labelledby="lib-loans-h">
        <h2 id="lib-loans-h">Out on loan</h2>
        {loans.status === 'loading' && <LoadingState label="Loading loans" />}
        {loans.status === 'error' && <ErrorState error={loans.error} onRetry={reloadLoans} />}
        {loans.status === 'ready' &&
          (loans.data.length === 0 ? (
            <EmptyState title="Nothing is out on loan" />
          ) : (
            <ul className="plain-list">
              {loans.data.map((l) => (
                <li key={l.id}>
                  <strong>{l.title}</strong> with {l.borrower}, due {formatDate(l.dueOn)}
                  {l.overdue && ` (${l.daysOverdue} days overdue)`}
                  {manage && (
                    <>
                      {' '}
                      <Button
                        variant="quiet"
                        disabled={l.renewals >= 2}
                        onClick={() =>
                          void act(() =>
                            apiRequest(session, `/api/v1/library/loans/${l.id}/renew`, { method: 'POST' }),
                          )
                        }
                      >{`Renew ${l.title} for ${l.borrower}`}</Button>{' '}
                      <Button
                        variant="quiet"
                        onClick={() =>
                          void act(() =>
                            apiRequest(session, `/api/v1/library/loans/${l.id}/return`, { method: 'POST' }),
                          )
                        }
                      >{`Take back ${l.title} from ${l.borrower}`}</Button>
                    </>
                  )}
                </li>
              ))}
            </ul>
          ))}
      </section>
      <section aria-labelledby="lib-cat-h">
        <h2 id="lib-cat-h">Catalogue</h2>
        <div className="form form--inline">
          <Field label="Find a title">
            {(p) => <input {...p} value={q} onChange={(e) => setQ(e.target.value)} />}
          </Field>
        </div>
        {items.status === 'loading' && <LoadingState label="Loading catalogue" />}
        {items.status === 'error' && <ErrorState error={items.error} onRetry={reloadItems} />}
        {items.status === 'ready' &&
          (shown.length === 0 ? (
            <EmptyState title="No titles found" />
          ) : (
            <ul className="plain-list">
              {shown.map((i) => (
                <li key={i.id}>
                  <strong>{i.title}</strong>
                  {i.author ? `, ${i.author}` : ''}:{' '}
                  {i.active ? `${i.available} of ${i.copies} in` : 'withdrawn'}{' '}
                  {manage && i.active && i.available > 0 && (
                    <Button
                      variant="quiet"
                      onClick={() => setLending(lending === i.id ? null : i.id)}
                    >{`Lend ${i.title}`}</Button>
                  )}
                  {manage && lending === i.id && yearId && (
                    <StudentFinder
                      yearId={yearId}
                      label={`Child borrowing ${i.title}`}
                      actionLabel={(n) => `Lend ${i.title} to ${n}`}
                      onPick={async (s) => {
                        const ok = await act(() =>
                          apiRequest(session, `/api/v1/library/items/${i.id}/loans`, {
                            method: 'POST',
                            body: { borrowerId: s.id, days: 14 },
                          }),
                        );
                        if (ok) setLending(null);
                        return ok;
                      }}
                    />
                  )}
                </li>
              ))}
            </ul>
          ))}
        {manage && (
          <>
            <h3>Add a title</h3>
            <div className="form form--inline">
              <Field label="Title">
                {(p) => (
                  <input
                    {...p}
                    value={form.title}
                    maxLength={200}
                    onChange={(e) => setForm({ ...form, title: e.target.value })}
                  />
                )}
              </Field>
              <Field label="Author">
                {(p) => (
                  <input
                    {...p}
                    value={form.author}
                    maxLength={120}
                    onChange={(e) => setForm({ ...form, author: e.target.value })}
                  />
                )}
              </Field>
              <Field label="Category">
                {(p) => (
                  <input
                    {...p}
                    value={form.category}
                    maxLength={60}
                    onChange={(e) => setForm({ ...form, category: e.target.value })}
                  />
                )}
              </Field>
              <Field label="Copies">
                {(p) => (
                  <input
                    {...p}
                    type="number"
                    min={1}
                    max={500}
                    value={form.copies}
                    onChange={(e) => setForm({ ...form, copies: e.target.value })}
                  />
                )}
              </Field>
            </div>
            <p className="form__actions">
              <Button
                variant="primary"
                disabled={form.title.trim().length < 1 || Number(form.copies) < 1}
                onClick={() => void add()}
              >
                Add title
              </Button>
            </p>
          </>
        )}
      </section>
    </>
  );
}

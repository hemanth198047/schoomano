import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { AcademicStructure, Campus, FoodMenu, FoodNeed, Me } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { PageHeader } from '../components/PageHeader';
import { StudentFinder } from '../components/StudentFinder';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { formatDate } from '../lib/format';

const has = (me: Me, ...keys: string[]) => me.roles.some((r) => keys.includes(r.roleKey));
export const canManageFood = (me: Me) => has(me, 'kitchen_manager', 'campus_admin', 'group_admin');
export const canSeeFood = (me: Me) => canManageFood(me) || has(me, 'teacher', 'principal');
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const ALLERGENS = [
  'GLUTEN',
  'DAIRY',
  'EGG',
  'PEANUT',
  'TREE_NUT',
  'SOY',
  'FISH',
  'SHELLFISH',
  'SESAME',
  'MUSTARD',
];
const MEALS = { BREAKFAST: 'Breakfast', LUNCH: 'Lunch', SNACK: 'Snack', DINNER: 'Dinner' } as const;
const label = (code: string) => code.toLowerCase().replace('_', ' ');

export function FoodPage({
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
      <PageHeader
        title="Food"
        lead="This week's menu with its allergens, and the children who need something different."
      />
      {!canSeeFood(me) ? (
        <EmptyState title="Not available">
          <p>The menu is for the kitchen, teachers and the principal.</p>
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
  const manage = canManageFood(me);
  const [menu, reloadMenu] = useApiResource<FoodMenu[]>(`/api/v1/campuses/${campusId}/food/menu?days=7`);
  const [needs, reloadNeeds] = useApiResource<FoodNeed[]>(
    manage ? `/api/v1/campuses/${campusId}/food/needs` : null,
  );
  const [structure] = useApiResource<AcademicStructure>(
    manage ? `/api/v1/campuses/${campusId}/academic-structure` : null,
  );
  const yearId = structure.status === 'ready' ? (structure.data.year?.id ?? null) : null;
  const [error, setError] = useState<string | null>(null);
  const [clashes, setClashes] = useState<{ menuId: string; list: FoodNeed[] } | null>(null);
  const [serving, setServing] = useState<string | null>(null);
  const [form, setForm] = useState({ date: '', meal: 'LUNCH', dishes: '', allergens: [] as string[] });
  const [needForm, setNeedForm] = useState<{
    id: string;
    name: string;
    avoid: string[];
    diet: string;
  } | null>(null);

  async function act(fn: () => Promise<unknown>, after: () => void): Promise<boolean> {
    setError(null);
    try {
      await fn();
      after();
      return true;
    } catch (e) {
      setError(message(e));
      return false;
    }
  }
  const toggle = (list: string[], code: string) =>
    list.includes(code) ? list.filter((c) => c !== code) : [...list, code];

  return (
    <>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      <section aria-labelledby="food-menu-h">
        <h2 id="food-menu-h">Menu for the next seven days</h2>
        {menu.status === 'loading' && <LoadingState label="Loading menu" />}
        {menu.status === 'error' && <ErrorState error={menu.error} onRetry={reloadMenu} />}
        {menu.status === 'ready' &&
          (menu.data.length === 0 ? (
            <EmptyState title="No menu yet" />
          ) : (
            <ul className="plain-list">
              {menu.data.map((m) => (
                <li key={m.id}>
                  <strong>
                    {formatDate(m.date)} {MEALS[m.meal as keyof typeof MEALS] ?? m.meal}
                  </strong>
                  : {m.dishes}
                  {m.allergens.length > 0 && ` Contains: ${m.allergens.map(label).join(', ')}.`}
                  {manage && (
                    <>
                      {' '}
                      <Button
                        variant="quiet"
                        onClick={() =>
                          void act(
                            async () => {
                              const list = await apiRequest<FoodNeed[]>(
                                session,
                                `/api/v1/food/menu/${m.id}/clashes`,
                              );
                              setClashes({ menuId: m.id, list });
                            },
                            () => undefined,
                          )
                        }
                      >{`Who cannot have ${m.dishes}`}</Button>{' '}
                      <Button
                        variant="quiet"
                        onClick={() => setServing(serving === m.id ? null : m.id)}
                      >{`Record a meal served for ${m.dishes}`}</Button>
                    </>
                  )}
                  {clashes?.menuId === m.id && (
                    <p>
                      {clashes.list.length === 0
                        ? 'No enrolled child avoids this meal.'
                        : `Do not serve: ${clashes.list.map((c) => c.student).join(', ')}.`}
                    </p>
                  )}
                  {serving === m.id && yearId && (
                    <StudentFinder
                      yearId={yearId}
                      label="Child served"
                      actionLabel={(n) => `Served ${n}`}
                      onPick={(s) =>
                        act(
                          () =>
                            apiRequest(session, `/api/v1/food/menu/${m.id}/servings`, {
                              method: 'POST',
                              body: { studentId: s.id },
                            }),
                          reloadMenu,
                        )
                      }
                    />
                  )}
                </li>
              ))}
            </ul>
          ))}
        {manage && (
          <>
            <h3>Set a meal</h3>
            <div className="form form--inline">
              <Field label="Date">
                {(p) => (
                  <input
                    {...p}
                    type="date"
                    value={form.date}
                    onChange={(e) => setForm({ ...form, date: e.target.value })}
                  />
                )}
              </Field>
              <Field label="Meal">
                {(p) => (
                  <select
                    {...p}
                    value={form.meal}
                    onChange={(e) => setForm({ ...form, meal: e.target.value })}
                  >
                    {Object.entries(MEALS).map(([k, v]) => (
                      <option key={k} value={k}>
                        {v}
                      </option>
                    ))}
                  </select>
                )}
              </Field>
              <Field label="Dishes">
                {(p) => (
                  <input
                    {...p}
                    value={form.dishes}
                    maxLength={500}
                    onChange={(e) => setForm({ ...form, dishes: e.target.value })}
                  />
                )}
              </Field>
            </div>
            <fieldset>
              <legend>Contains</legend>
              {ALLERGENS.map((a) => (
                <label key={a} style={{ marginRight: '1rem' }}>
                  <input
                    type="checkbox"
                    checked={form.allergens.includes(a)}
                    onChange={() => setForm({ ...form, allergens: toggle(form.allergens, a) })}
                  />{' '}
                  {label(a)}
                </label>
              ))}
            </fieldset>
            <p className="form__actions">
              <Button
                variant="primary"
                disabled={!form.date || form.dishes.trim().length < 2}
                onClick={() =>
                  void act(
                    () =>
                      apiRequest(session, `/api/v1/campuses/${campusId}/food/menu`, {
                        method: 'PUT',
                        body: { ...form, dishes: form.dishes.trim() },
                      }),
                    () => {
                      setForm({ date: '', meal: 'LUNCH', dishes: '', allergens: [] });
                      reloadMenu();
                    },
                  )
                }
              >
                Save meal
              </Button>
            </p>
          </>
        )}
      </section>
      {manage && (
        <section aria-labelledby="food-needs-h">
          <h2 id="food-needs-h">Children with dietary needs</h2>
          {needs.status === 'ready' &&
            (needs.data.length === 0 ? (
              <EmptyState title="No needs recorded" />
            ) : (
              <ul className="plain-list">
                {needs.data.map((n) => (
                  <li key={n.studentId}>
                    <strong>{n.student}</strong>:{' '}
                    {n.avoid.length > 0 ? `avoids ${n.avoid.map(label).join(', ')}` : 'no allergens'};{' '}
                    {n.diet === 'NONE' ? 'any diet' : label(n.diet)}
                    {n.note ? ` (${n.note})` : ''}
                  </li>
                ))}
              </ul>
            ))}
          {yearId && !needForm && (
            <StudentFinder
              yearId={yearId}
              label="Find a child to record a need for"
              actionLabel={(n) => `Record needs for ${n}`}
              onPick={async (s) => {
                const known =
                  needs.status === 'ready' ? needs.data.find((n) => n.studentId === s.id) : undefined;
                setNeedForm({
                  id: s.id,
                  name: s.displayName,
                  avoid: known?.avoid ?? [],
                  diet: known?.diet ?? 'NONE',
                });
                return true;
              }}
            />
          )}
          {needForm && (
            <fieldset>
              <legend>{`Needs of ${needForm.name}`}</legend>
              {ALLERGENS.map((a) => (
                <label key={a} style={{ marginRight: '1rem' }}>
                  <input
                    type="checkbox"
                    checked={needForm.avoid.includes(a)}
                    onChange={() => setNeedForm({ ...needForm, avoid: toggle(needForm.avoid, a) })}
                  />{' '}
                  {`Avoids ${label(a)}`}
                </label>
              ))}
              <Field label="Diet">
                {(p) => (
                  <select
                    {...p}
                    value={needForm.diet}
                    onChange={(e) => setNeedForm({ ...needForm, diet: e.target.value })}
                  >
                    <option value="NONE">Any</option>
                    <option value="VEG">Vegetarian</option>
                    <option value="VEGAN">Vegan</option>
                    <option value="JAIN">Jain</option>
                  </select>
                )}
              </Field>
              <p className="form__actions">
                <Button
                  variant="primary"
                  onClick={() =>
                    void act(
                      () =>
                        apiRequest(session, `/api/v1/students/${needForm.id}/meal-needs`, {
                          method: 'PUT',
                          body: { avoid: needForm.avoid, diet: needForm.diet },
                        }),
                      () => {
                        setNeedForm(null);
                        reloadNeeds();
                      },
                    )
                  }
                >
                  Save needs
                </Button>{' '}
                <Button variant="quiet" onClick={() => setNeedForm(null)}>
                  Cancel
                </Button>
              </p>
            </fieldset>
          )}
        </section>
      )}
    </>
  );
}

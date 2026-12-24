import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { FoodPage, canManageFood, canSeeFood } from './FoodPage';

const person = (roleKey: string): Me => ({
  personId: 'p1',
  displayName: 'Someone',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [{ roleKey, scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' }],
  children: [],
  policyVersion: 'test',
});
const campuses: Campus[] = [
  { id: 'n', code: 'N', name: 'North Campus', timeZone: 'Asia/Kolkata', status: 'ACTIVE', legalEntity: 'X' },
];
const lunch = {
  id: 'm1',
  date: '2026-12-28',
  meal: 'LUNCH',
  dishes: 'Rice and chutney',
  allergens: ['PEANUT'],
  served: 0,
};
const anaya = { studentId: 's1', student: 'Anaya Rao', avoid: ['PEANUT'], diet: 'VEG', note: null };
const server = (url: string, init: { method?: string }) => {
  if (url.endsWith('/clashes')) return { body: [anaya] };
  if (url.endsWith('/food/needs')) return { body: [anaya] };
  if (url.includes('/food/menu') && init.method === 'PUT') return { body: lunch };
  if (url.includes('/food/menu')) return { body: [lunch] };
  if (url.endsWith('/academic-structure'))
    return {
      body: { campusId: 'n', campusName: 'N', years: [], year: { id: 'y1' }, programmes: [], calendar: [] },
    };
  return { status: 404, body: { code: 'not_found', detail: 'no' } };
};

describe('FoodPage', () => {
  it('knows who sees and manages', () => {
    expect(canSeeFood(person('teacher'))).toBe(true);
    expect(canManageFood(person('teacher'))).toBe(false);
    expect(canManageFood(person('kitchen_manager'))).toBe(true);
    expect(canSeeFood(person('front_desk'))).toBe(false);
  });

  it('shows the kitchen who must not be served a meal', async () => {
    stubFetch(server);
    const { container } = renderWithApp(
      <FoodPage me={person('kitchen_manager')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText(/Contains: peanut/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Who cannot have Rice and chutney' }));
    expect(await screen.findByText('Do not serve: Anaya Rao.')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });

  it('keeps children needs away from teachers', async () => {
    const calls = stubFetch(server);
    renderWithApp(<FoodPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText(/Rice and chutney/)).toBeInTheDocument();
    expect(screen.queryByText('Children with dietary needs')).toBeNull();
    expect(calls.some((c) => c.url.includes('/food/needs'))).toBe(false);
  });
});

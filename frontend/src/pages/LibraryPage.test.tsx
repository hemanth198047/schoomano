import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { LibraryPage, canManageLibrary, canSeeLibrary } from './LibraryPage';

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
const book = {
  id: 'i1',
  title: 'Atlas of Birds',
  author: 'A. Writer',
  isbn: null,
  category: null,
  copies: 2,
  onLoan: 1,
  available: 1,
  active: true,
};
const loan = {
  id: 'l1',
  itemId: 'i1',
  title: 'Atlas of Birds',
  borrowerId: 's1',
  borrower: 'Anaya Rao',
  issuedOn: '2026-12-01',
  dueOn: '2026-12-10',
  renewals: 0,
  returnedOn: null,
  overdue: true,
  daysOverdue: 14,
};
const server = (url: string, init: { method?: string }) => {
  if (url.endsWith('/renew') || url.endsWith('/return')) return { body: loan };
  if (url.endsWith('/library/items') && init.method === 'POST') return { status: 201, body: book };
  if (url.endsWith('/library/items')) return { body: [book] };
  if (url.endsWith('/library/loans')) return { body: [loan] };
  if (url.endsWith('/academic-structure'))
    return {
      body: { campusId: 'n', campusName: 'N', years: [], year: { id: 'y1' }, programmes: [], calendar: [] },
    };
  return { status: 404, body: { code: 'not_found', detail: 'no' } };
};

describe('LibraryPage', () => {
  it('knows who sees and manages', () => {
    expect(canSeeLibrary(person('teacher'))).toBe(true);
    expect(canManageLibrary(person('teacher'))).toBe(false);
    expect(canManageLibrary(person('librarian'))).toBe(true);
    expect(canSeeLibrary(person('transport_attendant'))).toBe(false);
  });

  it('shows overdue loans and lets the librarian take a book back', async () => {
    const calls = stubFetch(server);
    const { container } = renderWithApp(
      <LibraryPage me={person('librarian')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText(/14 days overdue/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Take back Atlas of Birds from Anaya Rao' }));
    expect(calls.some((c) => c.url.endsWith('/library/loans/l1/return') && c.init.method === 'POST')).toBe(
      true,
    );
    expect(await axeViolations(container)).toEqual([]);
  });

  it('gives a teacher the catalogue without the librarian controls', async () => {
    stubFetch(server);
    renderWithApp(<LibraryPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText(/A\. Writer/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Take back/ })).toBeNull();
    expect(screen.queryByText('Add a title')).toBeNull();
  });
});

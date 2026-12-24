import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { HostelPage, canManageHostel, canSeeHostel } from './HostelPage';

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
const room = { id: 'r1', name: 'Block A 1', capacity: 4, occupied: 1, active: true };
const resident = {
  allotmentId: 'a1',
  roomId: 'r1',
  room: 'Block A 1',
  studentId: 's1',
  student: 'Anaya Rao',
  since: '2026-12-01',
  outNow: false,
};
const outing = {
  id: 'o1',
  studentId: 's2',
  student: 'Vivaan Shah',
  outAt: '2026-12-24T04:00:00Z',
  expectedBack: '2026-12-24T10:00:00Z',
  reason: 'Dentist',
  inAt: null,
  late: true,
};
const line = { studentId: 's1', student: 'Anaya Rao', room: 'Block A 1', outNow: false, status: null };
const server = (url: string, init: { method?: string }) => {
  if (url.endsWith('/roll-call') && init.method === 'PUT') return { body: { saved: 1 } };
  if (url.endsWith('/roll-call')) return { body: [line] };
  if (url.endsWith('/back')) return { body: { ...outing, inAt: '2026-12-24T11:00:00Z' } };
  if (url.endsWith('/hostel/outings')) return { body: [outing] };
  if (url.endsWith('/hostel/residents')) return { body: [resident] };
  if (url.endsWith('/hostel/rooms')) return { body: [room] };
  if (url.endsWith('/academic-structure'))
    return {
      body: { campusId: 'n', campusName: 'N', years: [], year: { id: 'y1' }, programmes: [], calendar: [] },
    };
  return { status: 404, body: { code: 'not_found', detail: 'no' } };
};

describe('HostelPage', () => {
  it('is for the warden and the campus office only', () => {
    expect(canSeeHostel(person('teacher'))).toBe(false);
    expect(canManageHostel(person('warden'))).toBe(true);
    expect(canManageHostel(person('campus_admin'))).toBe(true);
  });

  it('shows who is out late, takes the roll call and records a return', async () => {
    const calls = stubFetch(server);
    const { container } = renderWithApp(
      <HostelPage me={person('warden')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText(/Dentist/)).toBeInTheDocument();
    expect(screen.getByText(/\(late\)/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Anaya Rao present' }));
    expect(calls.some((c) => c.url.endsWith('/hostel/roll-call') && c.init.method === 'PUT')).toBe(true);
    await userEvent.click(screen.getByRole('button', { name: 'Vivaan Shah is back' }));
    expect(calls.some((c) => c.url.endsWith('/hostel/outings/o1/back') && c.init.method === 'POST')).toBe(
      true,
    );
    expect(await axeViolations(container)).toEqual([]);
  });

  it('shows a teacher nothing and asks for nothing', () => {
    const calls = stubFetch(server);
    renderWithApp(<HostelPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    expect(screen.getByText('Not available')).toBeInTheDocument();
    expect(calls.length).toBe(0);
  });
});

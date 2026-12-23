import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { TripsPage, canCountHeads, canManageTrips, canSeeTrips } from './TripsPage';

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
const structure = {
  campusId: 'n',
  campusName: 'North',
  years: [],
  year: { id: 'y1', label: '2026-27', startsOn: '2026-04-01', endsOn: '2027-03-31', status: 'ACTIVE' },
  calendar: [],
  programmes: [],
};
const today = new Date(Date.now() + 5.5 * 3600 * 1000).toISOString().slice(0, 10);
const museum = {
  id: 't1',
  name: 'Museum visit',
  destination: 'Science Museum',
  tripDate: today,
  costPaise: 50000,
  consentDeadline: today,
  capacity: 10,
  status: 'PLANNED',
  invited: 2,
  given: 1,
  declined: 0,
  departed: 0,
  returned: 0,
};

describe('TripsPage', () => {
  it('knows who does what', () => {
    expect(canManageTrips(person('campus_admin'))).toBe(true);
    expect(canManageTrips(person('teacher'))).toBe(false);
    expect(canCountHeads(person('teacher'))).toBe(true);
    expect(canSeeTrips(person('transport_attendant'))).toBe(false);
  });

  it('lets the campus office plan a trip', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/trips') && init.method === 'POST') return { status: 201, body: museum };
      if (url.endsWith('/trips')) return { body: [museum] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <TripsPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText('Museum visit')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await user.type(screen.getByLabelText('Trip name'), 'Fort');
    await user.type(screen.getByLabelText('Destination'), 'Old Fort');
    await user.type(screen.getByLabelText('Trip date'), '2026-12-20');
    await user.type(screen.getByLabelText('Consent needed by'), '2026-12-10');
    await user.clear(screen.getByLabelText('Cost per child (rupees)'));
    await user.type(screen.getByLabelText('Cost per child (rupees)'), '250');
    await user.click(screen.getByLabelText(/Ask guardians for a signed consent/));
    await user.click(screen.getByRole('button', { name: 'Plan trip' }));
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'POST')?.init.body))).toMatchObject({
      requiresDeclaration: true,
      name: 'Fort',
      tripDate: '2026-12-20',
      consentDeadline: '2026-12-10',
      costPaise: 25000,
    });
  });

  it('shows what is missing before a trip can go, and lets the office fix it', async () => {
    let plan: unknown = null;
    const notReady = () => ({
      plan,
      staff: [],
      consenting: 4,
      awaitingAnswer: 2,
      staffNeeded: 1,
      ready: false,
      problems: ['Name a lead for the trip.', '2 children have not been answered for yet.'],
    });
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/trips/t1/readiness')) return { body: notReady() };
      if (url.endsWith('/trips/t1/plan') && init.method === 'PUT') {
        plan = JSON.parse(String(init.body));
        return { body: notReady() };
      }
      if (url.endsWith('/trips/t1/remind-consent')) return { body: { guardians: 3 } };
      if (url.endsWith('/trips/t1/staff') && init.method === 'POST') return { status: 201, body: notReady() };
      if (url.endsWith('/trips/t1/day-sheet'))
        return {
          body: {
            tripName: 'Museum visit',
            destination: 'Science Museum',
            tripDate: today,
            emergencyLine: '+91 80 5550 1000',
            staff: [],
            children: [
              {
                studentId: 's1',
                name: 'Anaya Rao',
                medicalDeclaration: 'Asthma, inhaler in the bag',
                emergencyPhone: '+919800000010',
                departed: false,
                returned: false,
                guardians: [{ name: 'Meera Rao', mobile: '+919800000001' }],
              },
            ],
          },
        };
      if (url.endsWith('/staff'))
        return { body: [{ personId: 'st1', name: 'Ravi Kumar', status: 'ACTIVE' }] };
      if (url.endsWith('/participants')) return { body: [] };
      if (url.endsWith('/trips')) return { body: [museum] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <TripsPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />,
    );
    await user.click(await screen.findByRole('button', { name: 'Open Museum visit' }));
    expect(await screen.findByText('Name a lead for the trip.')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);

    const save = screen.getByRole('button', { name: 'Save safety plan' });
    expect(save).toBeDisabled();
    await user.type(screen.getByLabelText(/^Risk assessment/), 'Roads crossed in a line, water carried.');
    await user.type(screen.getByLabelText(/^Emergency phone line/), '+91 80 5550 1000');
    await user.click(save);
    await vi.waitFor(() => expect(plan).not.toBeNull());
    expect(plan).toEqual({
      riskAssessment: 'Roads crossed in a line, water carried.',
      maxStudentsPerStaff: 10,
      emergencyLine: '+91 80 5550 1000',
    });

    await user.selectOptions(screen.getByLabelText('Staff member'), 'st1');
    await user.selectOptions(screen.getByLabelText('Part'), 'LEAD');
    await user.click(screen.getByRole('button', { name: 'Add to trip' }));
    const add = calls.find((c) => c.url.endsWith('/trips/t1/staff') && c.init.method === 'POST')!;
    expect(JSON.parse(String(add.init.body))).toEqual({ staffId: 'st1', role: 'LEAD' });

    await user.click(screen.getByRole('button', { name: 'Remind guardians who have not answered (2)' }));
    expect(await screen.findByText('Reminded 3 guardians.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Show day sheet for Museum visit' }));
    expect(await screen.findByText(/Anaya Rao: Meera Rao \+919800000001/)).toBeInTheDocument();
    expect(
      screen.getByText(/Health: Asthma, inhaler in the bag. Day phone: \+919800000010/),
    ).toBeInTheDocument();
  });

  it('lets the group admin invoice the trip fee and says who was left out', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/invoices') && init.method === 'POST')
        return { body: { invoiced: 2, alreadyInvoiced: 1, withoutConsent: 3, totalPaise: 100000 } };
      if (url.endsWith('/participants')) return { body: [] };
      if (url.endsWith('/trips')) return { body: [museum] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<TripsPage me={person('group_admin')} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: 'Open Museum visit' }));
    await user.click(await screen.findByRole('button', { name: 'Invoice the fee for Museum visit' }));
    expect(await screen.findByText(/Invoiced 2 children/)).toHaveTextContent(
      'Invoiced 2 children (₹1,000.00). 1 already invoiced, 3 without consent.',
    );
    const post = calls.find((c) => c.url.endsWith('/trips/t1/invoices'));
    expect(JSON.parse(String(post?.init.body))).toEqual({ dueOn: today });
  });

  it('does not offer the fee button for a free trip', async () => {
    stubFetch((url) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/participants')) return { body: [] };
      if (url.endsWith('/trips')) return { body: [{ ...museum, costPaise: 0 }] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<TripsPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: 'Open Museum visit' }));
    await screen.findByText('Nobody invited yet.');
    expect(screen.queryByRole('button', { name: /Invoice the fee/ })).not.toBeInTheDocument();
  });

  it('lets a teacher count heads only for children with consent', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/headcount') && init.method === 'POST') return { body: {} };
      if (url.endsWith('/participants'))
        return {
          body: [
            {
              id: 'p1',
              studentId: 's1',
              name: 'Anaya Rao',
              consent: 'GIVEN',
              departed: false,
              returned: false,
            },
            {
              id: 'p2',
              studentId: 's2',
              name: 'Vihaan Iyer',
              consent: 'NONE',
              departed: false,
              returned: false,
            },
          ],
        };
      if (url.endsWith('/trips')) return { body: [museum] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<TripsPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    expect(screen.queryByText('Plan a trip')).not.toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: 'Open Museum visit' }));
    expect(await screen.findByText('Vihaan Iyer')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Vihaan Iyer left' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Cancel Museum visit/ })).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Anaya Rao left' }));
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'POST')?.init.body))).toEqual({
      studentId: 's1',
      checkpoint: 'DEPARTED',
    });
  });
});

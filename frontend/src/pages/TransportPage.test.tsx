import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { TransportPage, canManageTransport, canRecordBoarding, canSeeTransport } from './TransportPage';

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
const route = {
  id: 'r1',
  name: 'North 1',
  vehicleId: 'v1',
  vehicle: 'KA01AB1234',
  capacity: 30,
  driverName: 'Ramesh',
  driverPhone: null,
  assigned: 1,
  stops: [
    { id: 's1', sequence: 1, name: 'Lake Gate', pickupTime: '07:10:00' },
    { id: 's2', sequence: 2, name: 'Market Corner', pickupTime: '07:25:00' },
  ],
};

describe('TransportPage', () => {
  it('knows who does what', () => {
    expect(canManageTransport(person('campus_admin'))).toBe(true);
    expect(canManageTransport(person('transport_attendant'))).toBe(false);
    expect(canRecordBoarding(person('transport_attendant'))).toBe(true);
    expect(canSeeTransport(person('teacher'))).toBe(false);
  });

  it('lets an attendant report an incident and the office close it and tell guardians', async () => {
    let incidents: unknown[] = [];
    const incident = {
      id: 'i1',
      routeId: 'r1',
      route: 'North 1',
      kind: 'BREAKDOWN',
      severity: 'MAJOR',
      description: 'The bus broke down near the lake gate',
      occurredAt: '2026-12-15T02:00:00Z',
      reportedBy: 'Attendant',
      status: 'OPEN',
      resolution: null,
      resolvedBy: null,
      resolvedAt: null,
      notifiedAt: null,
      notifiedCount: null,
    };
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/transport-documents')) return { body: [] };
      if (url.endsWith('/routes')) return { body: [route] };
      if (url.endsWith('/vehicles')) return { body: [] };
      if (url.endsWith('/routes/r1/incidents') && init.method === 'POST') {
        incidents = [incident];
        return { status: 201, body: incident };
      }
      if (url.endsWith('/incidents/i1/notify')) {
        incidents = [{ ...incident, notifiedAt: '2026-12-15T02:05:00Z', notifiedCount: 3 }];
        return { body: incidents[0] };
      }
      if (url.endsWith('/incidents/i1/close')) {
        incidents = [
          {
            ...(incidents[0] as object),
            status: 'RESOLVED',
            resolution: 'Replacement bus sent',
            resolvedBy: 'Office',
          },
        ];
        return { body: incidents[0] };
      }
      if (url.endsWith('/incidents')) return { body: incidents };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <TransportPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText('No incidents recorded')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    const form = screen.getByRole('form', { name: 'Report an incident' });
    await user.selectOptions(within(form).getByLabelText('What kind'), 'BREAKDOWN');
    await user.selectOptions(within(form).getByLabelText('How serious'), 'MAJOR');
    await user.type(within(form).getByLabelText('What happened'), 'The bus broke down near the lake gate');
    await user.click(within(form).getByRole('button', { name: 'Record incident' }));
    const post = calls.find((c) => c.url.endsWith('/routes/r1/incidents'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      kind: 'BREAKDOWN',
      severity: 'MAJOR',
      description: 'The bus broke down near the lake gate',
    });
    await user.click(
      await screen.findByRole('button', { name: 'Tell guardians about breakdown on North 1' }),
    );
    expect(await screen.findByText('Guardians told (3 notices).')).toBeInTheDocument();
    await user.type(
      screen.getByLabelText('What was done about breakdown on North 1'),
      'Replacement bus sent',
    );
    await user.click(screen.getByRole('button', { name: 'Close breakdown on North 1' }));
    expect(await screen.findByText(/Closed by Office: Replacement bus sent/)).toBeInTheDocument();
  });

  it('shows the campus office routes and lets it add a route', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/transport-documents')) return { body: [] };
      if (url.endsWith('/routes') && init.method === 'POST') return { status: 201, body: route };
      if (url.endsWith('/routes')) return { body: [route] };
      if (url.endsWith('/vehicles'))
        return { body: [{ id: 'v1', registration: 'KA01AB1234', capacity: 30 }] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <TransportPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText('North 1', { selector: 'strong' })).toBeInTheDocument();
    expect(screen.getByText(/07:10 Lake Gate/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /roster/ })).not.toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await user.type(screen.getByLabelText('Route name'), 'South 2');
    await user.type(screen.getByLabelText('Driver name'), 'Imran');
    await user.click(screen.getByRole('button', { name: 'Add route' }));
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'POST')?.init.body))).toMatchObject({
      name: 'South 2',
      driverName: 'Imran',
    });
  });

  it('lets the office edit a route, reorder and remove stops, and shows why a vehicle cannot retire', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/transport-documents')) return { body: [] };
      if (url.endsWith('/vehicles/v1/retire'))
        return {
          status: 409,
          body: {
            code: 'vehicle_in_use',
            detail: 'This vehicle is on a running route. Move the route to another vehicle first.',
          },
        };
      if (url.endsWith('/incidents')) return { body: [] };
      if (init.method === 'PUT' || init.method === 'DELETE' || url.endsWith('/move')) return { body: route };
      if (url.endsWith('/routes')) return { body: [route] };
      if (url.endsWith('/vehicles'))
        return { body: [{ id: 'v1', registration: 'KA01AB1234', capacity: 30 }] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <TransportPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText('North 1', { selector: 'strong' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Move Lake Gate up' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Move Market Corner down' })).toBeDisabled();
    expect(await axeViolations(container)).toEqual([]);

    await user.click(screen.getByRole('button', { name: 'Move Market Corner up' }));
    expect(calls.find((c) => c.url.endsWith('/route-stops/s2/move'))?.init.body).toBe(
      JSON.stringify({ direction: 'UP' }),
    );
    await user.click(screen.getByRole('button', { name: 'Remove Lake Gate' }));
    expect(calls.some((c) => c.url.endsWith('/route-stops/s1') && c.init.method === 'DELETE')).toBe(true);

    await user.click(screen.getByRole('button', { name: 'Edit North 1' }));
    const driver = screen.getByLabelText('Driver of North 1');
    await user.clear(driver);
    await user.type(driver, 'Suresh');
    await user.click(screen.getByRole('button', { name: 'Save North 1' }));
    const put = calls.find((c) => c.url.endsWith('/routes/r1') && c.init.method === 'PUT')!;
    expect(JSON.parse(String(put.init.body))).toMatchObject({
      driverName: 'Suresh',
      vehicleId: 'v1',
      driverPhone: null,
    });

    await user.click(screen.getByRole('button', { name: 'Retire KA01AB1234' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('on a running route');
  });

  it('lists what was retired and brings it back', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/transport-documents')) return { body: [] };
      if (url.endsWith('/retired-transport'))
        return {
          body: {
            vehicles: [],
            routes: [{ id: 'r9', name: 'Old East', vehicle: null, driverName: 'Imran' }],
          },
        };
      if (url.endsWith('/routes/r9/restore') && init.method === 'POST') return { body: { status: 'ACTIVE' } };
      if (url.endsWith('/routes')) return { body: [route] };
      if (url.endsWith('/vehicles'))
        return { body: [{ id: 'v1', registration: 'KA01AB1234', capacity: 30 }] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<TransportPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: 'Bring back Old East' }));
    expect(calls.some((c) => c.url.endsWith('/routes/r9/restore') && c.init.method === 'POST')).toBe(true);
  });

  it('lets the attendant mark a child on and off the bus', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/transport-documents')) return { body: [] };
      if (url.endsWith('/boarding') && init.method === 'POST') return { body: {} };
      if (url.includes('/roster'))
        return {
          body: [
            {
              assignmentId: 'a1',
              studentId: 'st1',
              name: 'Anaya Rao',
              stop: 'Lake Gate',
              pickupTime: '07:10:00',
              today: [],
            },
          ],
        };
      if (url.endsWith('/routes')) return { body: [route] };
      if (url.endsWith('/vehicles')) return { status: 404, body: { code: 'not_found', detail: 'no' } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(
      <TransportPage me={person('transport_attendant')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(screen.queryByText('Add a vehicle')).not.toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: 'Open North 1 roster' }));
    await user.selectOptions(await screen.findByLabelText('Trip'), 'MORNING');
    await user.click(await screen.findByRole('button', { name: 'Anaya Rao got on' }));
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'POST')?.init.body))).toMatchObject({
      studentId: 'st1',
      trip: 'MORNING',
      event: 'BOARDED',
    });
  });
  it('shows papers that have run out and records a renewal', async () => {
    let papers = [
      {
        id: 'd1',
        subjectType: 'VEHICLE',
        subjectId: 'v1',
        subject: 'KA01AB1234',
        kind: 'INSURANCE',
        reference: 'POL-77',
        issuedOn: null,
        validUntil: '2026-12-01',
        state: 'EXPIRED',
        daysLeft: -15,
      },
    ];
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/transport-documents')) return { body: papers };
      if (url.endsWith('/vehicles/v1/documents') && init.method === 'POST') {
        papers = [
          { ...papers[0]!, reference: 'POL-78', validUntil: '2027-12-01', state: 'VALID', daysLeft: 350 },
        ];
        return { status: 201, body: { id: 'd2' } };
      }
      if (url.endsWith('/incidents')) return { body: [] };
      if (url.endsWith('/routes')) return { body: [route] };
      if (url.endsWith('/vehicles'))
        return { body: [{ id: 'v1', registration: 'KA01AB1234', capacity: 30 }] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<TransportPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText('Expired')).toBeInTheDocument();
    await user.selectOptions(await screen.findByLabelText('Which vehicle'), 'v1');
    await user.type(screen.getByLabelText('Number or reference'), 'POL-78');
    await user.type(screen.getByLabelText('Valid until'), '2027-12-01');
    await user.click(screen.getByRole('button', { name: 'Save paper' }));
    expect(
      JSON.parse(String(calls.find((c) => c.url.endsWith('/vehicles/v1/documents'))?.init.body)),
    ).toEqual({ kind: 'INSURANCE', reference: 'POL-78', validUntil: '2027-12-01' });
    expect(await screen.findByText('Valid')).toBeInTheDocument();
  });
});

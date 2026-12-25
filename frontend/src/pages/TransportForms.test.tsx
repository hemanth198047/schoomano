import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Campus, Me } from '../api/types';
import { renderWithApp, stubFetch } from '../test/render';
import { TransportPage } from './TransportPage';

const office: Me = {
  personId: 'p1',
  displayName: 'Office',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [{ roleKey: 'campus_admin', scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' }],
  children: [],
  policyVersion: 'test',
};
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
  vehicleId: null,
  vehicle: null,
  capacity: 0,
  driverName: 'Ramesh',
  driverPhone: null,
  assigned: 0,
  stops: [{ id: 's1', sequence: 1, name: 'Lake Gate', pickupTime: '07:10:00' }],
};

describe('TransportPage forms', () => {
  it('adds a vehicle and a stop, and shows the school why a save was refused', async () => {
    let refuse = true;
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/transport-documents')) return { body: [] };
      if (url.endsWith('/routes')) return { body: [route] };
      if (url.endsWith('/vehicles') && init.method === 'POST') {
        if (refuse) {
          refuse = false;
          return {
            status: 409,
            body: { code: 'registration_in_use', detail: 'That registration is already on file.' },
          };
        }
        return { status: 201, body: { id: 'v1' } };
      }
      if (url.endsWith('/vehicles')) return { body: [] };
      if (url.endsWith('/routes/r1/stops') && init.method === 'POST')
        return {
          status: 422,
          body: { code: 'time_order', detail: 'A stop cannot be earlier than the one before it.' },
        };
      if (url.endsWith('/incidents')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<TransportPage me={office} campuses={campuses} selectedCampusId="n" />);
    await screen.findByText('Add a vehicle');
    const add = screen.getByRole('button', { name: 'Add vehicle' });
    expect(add).toBeDisabled();
    await user.type(screen.getByLabelText('Registration number'), 'KA01AB1234');
    await user.type(screen.getByLabelText('Seats'), '0');
    expect(add).toBeDisabled();
    await user.clear(screen.getByLabelText('Seats'));
    await user.type(screen.getByLabelText('Seats'), '40');
    await user.click(add);
    expect(await screen.findByText('That registration is already on file.')).toBeInTheDocument();
    await user.click(add);
    const post = calls.filter((c) => c.url.endsWith('/vehicles') && c.init.method === 'POST');
    expect(post).toHaveLength(2);
    expect(JSON.parse(String(post[1]!.init.body))).toEqual({ registration: 'KA01AB1234', capacity: 40 });
    expect(screen.getByLabelText('Registration number')).toHaveValue('');
    expect(screen.queryByText('That registration is already on file.')).not.toBeInTheDocument();

    await user.type(screen.getByLabelText('New stop on North 1'), 'Market Corner');
    await user.type(screen.getByLabelText('Pick-up time at the new stop on North 1'), '07:05');
    await user.click(screen.getByRole('button', { name: 'Add stop to North 1' }));
    expect(await screen.findByText('A stop cannot be earlier than the one before it.')).toBeInTheDocument();
  });

  it('puts a child on a bus, and tells the office when the bus is full', async () => {
    let full = true;
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/transport-documents')) return { body: [] };
      if (url.endsWith('/routes')) return { body: [route] };
      if (url.endsWith('/vehicles')) return { body: [] };
      if (url.includes('/students?limit=8&q=Anaya'))
        return { body: { students: [{ id: 'st1', displayName: 'Anaya Rao', schoolRef: 'S-1' }] } };
      if (url.endsWith('/transport-assignments') && init.method === 'POST') {
        if (full) {
          full = false;
          return { status: 409, body: { code: 'route_full', detail: 'This bus has no free seats.' } };
        }
        return { status: 201, body: {} };
      }
      if (url.endsWith('/incidents')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<TransportPage me={office} campuses={campuses} selectedCampusId="n" />);
    await screen.findByText('Put a child on a bus');
    const search = screen.getByRole('button', { name: 'Search' });
    expect(search).toBeDisabled();
    await user.type(screen.getByLabelText('Find the child'), 'Anaya');
    await user.click(search);
    await user.click(await screen.findByRole('button', { name: 'Choose Anaya Rao' }));
    const section = screen.getByRole('heading', { name: 'Put a child on a bus' }).closest('section')!;
    const assign = within(section).getByRole('button', { name: 'Assign' });
    expect(assign).toBeDisabled();
    await user.selectOptions(within(section).getByLabelText('Route'), 'r1');
    await user.selectOptions(within(section).getByLabelText('Stop'), 's1');
    await user.click(assign);
    expect(await screen.findByText('This bus has no free seats.')).toBeInTheDocument();
    await user.click(assign);
    expect(await screen.findByText('Assigned.')).toBeInTheDocument();
    const post = calls.filter((c) => c.url.endsWith('/transport-assignments') && c.init.method === 'POST');
    expect(JSON.parse(String(post[1]!.init.body))).toEqual({ studentId: 'st1', routeId: 'r1', stopId: 's1' });
  });
});

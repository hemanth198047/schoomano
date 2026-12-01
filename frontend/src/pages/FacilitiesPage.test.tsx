import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { FacilitiesPage, canManageFacilities, canSeeFacilities } from './FacilitiesPage';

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
const hall = { id: 'r1', code: 'HALL', name: 'Main Hall', capacity: 200, status: 'ACTIVE' };
const booking = {
  id: 'b1',
  roomId: 'r1',
  roomName: 'Main Hall',
  purpose: 'Assembly',
  startsAt: '2026-12-01T04:00:00Z',
  endsAt: '2026-12-01T05:00:00Z',
  bookedBy: 'Ravi Kumar',
  mine: true,
  status: 'BOOKED',
  seriesId: null,
  decisionNote: null,
};
const club = { ...booking, id: 'b2', purpose: 'Chess club', seriesId: 'ser1' };
const fan = {
  id: 'm1',
  roomId: 'r1',
  roomName: 'Main Hall',
  title: 'Broken fan',
  description: null,
  priority: 'URGENT',
  status: 'IN_PROGRESS',
  reportedBy: 'Ravi Kumar',
  reportedAt: '2026-11-27T04:00:00Z',
  resolution: null,
  resolvedAt: null,
  assignedToId: null,
  assignedTo: null,
  reportedById: 'p1',
  photos: [{ id: 'ph1', fileName: 'fan.jpg' }],
};
const projector = { id: 'e1', roomId: 'r1', item: 'Projector', quantity: 2 };
const plan = {
  id: 'pl1',
  title: 'Service extinguishers',
  description: null,
  roomId: null,
  roomName: null,
  priority: 'URGENT',
  everyDays: 180,
  nextDue: '2026-12-20',
  active: true,
  by: 'Asha',
};
const waiting = { ...booking, id: 'b3', purpose: 'Parents talk', status: 'PENDING', mine: false };
const needsApproval = true;
const server = (url: string, init: { method?: string }) => {
  if (url.endsWith('/room-approval')) return { body: needsApproval ? ['r1'] : [] };
  if (url.endsWith('/rooms/r1/approval') && init.method === 'PUT') return { body: { required: false } };
  if (url.endsWith('/bookings/b3/approve') || url.endsWith('/bookings/b3/reject'))
    return { body: { ...waiting, status: 'BOOKED' } };
  if (url.includes('/maintenance-plans/') && init.method === 'POST')
    return { body: { ...plan, active: false } };
  if (url.endsWith('/maintenance-plans') && init.method === 'POST') return { status: 201, body: plan };
  if (url.endsWith('/maintenance-plans')) return { body: [plan] };
  if (url.includes('/room-equipment/') && init.method === 'DELETE') return { status: 204, body: null };
  if (url.endsWith('/room-equipment')) return { body: [projector] };
  if (url.endsWith('/equipment') && init.method === 'PUT') return { body: projector };
  if (url.endsWith('/assignees'))
    return { body: [{ personId: 's1', name: 'Gita Nair', designation: 'Caretaker' }] };
  if (url.endsWith('/rooms')) return { body: [hall] };
  if (url.includes('/booking-series/')) return { body: { cancelled: 3 } };
  if (url.includes('/bookings/recurring') && init.method === 'POST')
    return { status: 201, body: { seriesId: 'ser1', bookings: [club] } };
  if (url.includes('/bookings') && init.method === 'POST') return { status: 201, body: booking };
  if (url.includes('/bookings')) return { body: [booking, club] };
  if (url.includes('/maintenance') && init.method === 'POST') return { body: fan };
  if (url.includes('/maintenance')) return { body: [fan] };
  return { status: 404, body: { code: 'not_found', detail: 'no' } };
};

describe('FacilitiesPage', () => {
  it('knows who sees and manages', () => {
    expect(canSeeFacilities(person('teacher'))).toBe(true);
    expect(canSeeFacilities(person('transport_attendant'))).toBe(false);
    expect(canManageFacilities(person('teacher'))).toBe(false);
    expect(canManageFacilities(person('campus_admin'))).toBe(true);
  });

  it('lets a teacher book a room in Indian time and report a problem, but not run the repairs', async () => {
    const calls = stubFetch(server);
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <FacilitiesPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText('Broken fan')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Resolve/ })).not.toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await user.selectOptions(screen.getByLabelText('Room'), 'r1');
    await user.type(screen.getByLabelText('What for'), 'Debate');
    await user.type(screen.getByLabelText('From'), '2026-12-02T10:00');
    await user.type(screen.getByLabelText('Until'), '2026-12-02T11:30');
    await user.click(screen.getByRole('button', { name: 'Book room' }));
    const post = calls.find((c) => c.init.method === 'POST' && c.url.includes('/bookings'));
    expect(JSON.parse(String(post?.init.body))).toEqual({
      purpose: 'Debate',
      startsAt: '2026-12-02T10:00:00+05:30',
      endsAt: '2026-12-02T11:30:00+05:30',
    });
  });

  it('shows a waiting booking, lets the office approve or reject it and switch the rule off', async () => {
    const calls = stubFetch((url, init) =>
      url.endsWith('/campuses/n/bookings') ? { body: [waiting] } : server(url, init),
    );
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <FacilitiesPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText('Waiting for approval')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await user.click(screen.getByRole('button', { name: 'Approve Main Hall booking for Parents talk' }));
    expect(calls.some((c) => c.url.endsWith('/bookings/b3/approve') && c.init.method === 'POST')).toBe(true);
    await user.click(screen.getByRole('button', { name: 'Reject Main Hall booking for Parents talk' }));
    expect(calls.some((c) => c.url.endsWith('/bookings/b3/reject'))).toBe(true);
    const box = await screen.findByRole('checkbox', { name: 'Main Hall' });
    expect(box).toBeChecked();
    await user.click(box);
    const put = calls.find((c) => c.url.endsWith('/rooms/r1/approval'));
    expect(JSON.parse(String(put?.init.body))).toEqual({ required: false });
  });

  it('tells a teacher that the room waits for approval and hides the decisions', async () => {
    stubFetch((url, init) =>
      url.endsWith('/campuses/n/bookings') ? { body: [waiting] } : server(url, init),
    );
    const user = userEvent.setup();
    renderWithApp(<FacilitiesPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    await screen.findByText('Waiting for approval');
    expect(screen.queryByRole('button', { name: /^Approve/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText('Room'), 'r1');
    expect(screen.getByText(/needs approval/)).toBeInTheDocument();
  });

  it('books the same slot every week and cancels the whole series', async () => {
    const calls = stubFetch(server);
    const user = userEvent.setup();
    renderWithApp(<FacilitiesPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    await screen.findByText('Broken fan');
    expect(screen.getAllByRole('button', { name: /Cancel every upcoming/ })).toHaveLength(1);
    await user.selectOptions(screen.getByLabelText('Room'), 'r1');
    await user.type(screen.getByLabelText('What for'), 'Chess club');
    await user.type(screen.getByLabelText('From'), '2026-12-02T15:00');
    await user.type(screen.getByLabelText('Until'), '2026-12-02T16:00');
    await user.selectOptions(screen.getByLabelText(/Repeat/), '4');
    await user.click(screen.getByRole('button', { name: 'Book room' }));
    const post = calls.find((c) => c.url.endsWith('/rooms/r1/bookings/recurring'));
    expect(JSON.parse(String(post?.init.body))).toEqual({
      purpose: 'Chess club',
      startsAt: '2026-12-02T15:00:00+05:30',
      endsAt: '2026-12-02T16:00:00+05:30',
      weeks: 4,
    });
    await user.click(
      screen.getByRole('button', { name: 'Cancel every upcoming Chess club booking in Main Hall' }),
    );
    expect(calls.some((c) => c.url.endsWith('/booking-series/ser1/cancel') && c.init.method === 'POST')).toBe(
      true,
    );
  });

  it('shows what is in each room, and lets the office add and remove items', async () => {
    const calls = stubFetch(server);
    const user = userEvent.setup();
    renderWithApp(<FacilitiesPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText(/Projector × 2/)).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText('Room for equipment'), 'r1');
    await user.type(screen.getByLabelText(/^Item/), 'Whiteboard');
    await user.clear(screen.getByLabelText('How many'));
    await user.type(screen.getByLabelText('How many'), '3');
    await user.click(screen.getByRole('button', { name: 'Save item' }));
    const put = calls.find((c) => c.init.method === 'PUT' && c.url.endsWith('/rooms/r1/equipment'));
    expect(JSON.parse(String(put?.init.body))).toEqual({ item: 'Whiteboard', quantity: 3 });
    await user.click(screen.getByRole('button', { name: 'Remove Projector from Main Hall' }));
    expect(calls.some((c) => c.init.method === 'DELETE' && c.url.endsWith('/room-equipment/e1'))).toBe(true);
  });

  it('shows equipment to a teacher without the editing controls', async () => {
    stubFetch(server);
    renderWithApp(<FacilitiesPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText(/Projector × 2/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save item' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Remove Projector/ })).not.toBeInTheDocument();
  });

  it('shows photos of a problem and lets the reporter add one', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/maintenance/m1/photos') && init.method === 'POST') return { status: 201, body: fan };
      return server(url, init);
    });
    const user = userEvent.setup();
    renderWithApp(<FacilitiesPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByRole('button', { name: 'Photo fan.jpg for Broken fan' })).toBeInTheDocument();
    const file = new File([new Uint8Array([0x89, 0x50, 0x4e, 0x47])], 'broken.png', { type: 'image/png' });
    await user.upload(screen.getByLabelText(/Add a photo to Broken fan/), file);
    const post = calls.find((c) => c.url.endsWith('/maintenance/m1/photos') && c.init.method === 'POST');
    expect(post).toBeDefined();
    expect(post?.init.body).toBeInstanceOf(FormData);
  });

  it('does not offer photos to someone else on an open problem', async () => {
    stubFetch((url, init) =>
      url.endsWith('/maintenance') && init.method !== 'POST'
        ? { body: [{ ...fan, reportedById: 'someone-else' }] }
        : server(url, init),
    );
    renderWithApp(<FacilitiesPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText('Broken fan')).toBeInTheDocument();
    expect(screen.queryByLabelText(/Add a photo to/)).not.toBeInTheDocument();
  });

  it('shows planned jobs, and lets the office plan and stop them', async () => {
    const calls = stubFetch(server);
    const user = userEvent.setup();
    renderWithApp(<FacilitiesPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText(/every 180 days/)).toBeInTheDocument();
    await user.type(screen.getByLabelText(/^Job/), 'Clean water tanks');
    await user.clear(screen.getByLabelText(/^Repeat every/));
    await user.type(screen.getByLabelText(/^Repeat every/), '90');
    await user.type(screen.getByLabelText('First due'), '2026-12-15');
    await user.click(screen.getByRole('button', { name: 'Save planned job' }));
    const post = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/maintenance-plans'));
    expect(JSON.parse(String(post?.init.body))).toEqual({
      title: 'Clean water tanks',
      priority: 'NORMAL',
      everyDays: 90,
      firstDue: '2026-12-15',
    });
    await user.click(screen.getByRole('button', { name: 'Stop planned job Service extinguishers' }));
    expect(calls.some((c) => c.url.endsWith('/maintenance-plans/pl1/stop'))).toBe(true);
  });

  it('shows planned jobs to a teacher without the planning controls', async () => {
    stubFetch(server);
    renderWithApp(<FacilitiesPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText(/every 180 days/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save planned job' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Stop planned job/ })).not.toBeInTheDocument();
  });

  it('lets the campus office resolve a problem with a note', async () => {
    const calls = stubFetch(server);
    const user = userEvent.setup();
    renderWithApp(<FacilitiesPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: 'Resolve Broken fan' }));
    await user.type(screen.getByLabelText('What was done for Broken fan'), 'Replaced the capacitor');
    await user.click(screen.getByRole('button', { name: 'Save resolution' }));
    const post = calls.find((c) => c.url.endsWith('/resolve'));
    expect(JSON.parse(String(post?.init.body))).toEqual({ resolution: 'Replaced the capacitor' });
  });
  it('lets the campus office give a problem to a named person', async () => {
    const calls = stubFetch(server);
    const user = userEvent.setup();
    renderWithApp(<FacilitiesPage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    await user.selectOptions(await screen.findByLabelText('Give Broken fan to'), 's1');
    const post = calls.find((c) => c.url.endsWith('/maintenance/m1/assign'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({ personId: 's1' });
  });

  it('does not offer assigning to a teacher', async () => {
    stubFetch(server);
    renderWithApp(<FacilitiesPage me={person('teacher')} campuses={campuses} selectedCampusId="n" />);
    await screen.findByText('Broken fan');
    expect(screen.queryByLabelText('Give Broken fan to')).not.toBeInTheDocument();
  });
});

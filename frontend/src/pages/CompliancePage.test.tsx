import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { CompliancePage, canManageCompliance, canSeeCompliance } from './CompliancePage';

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
const fire = {
  id: 'i1',
  title: 'Fire certificate',
  category: 'FIRE_SAFETY',
  ownerName: 'Estates head',
  repeatMonths: 12,
  nextDueOn: '2026-11-20',
  status: 'ACTIVE',
  standing: 'OVERDUE',
  lastDoneOn: null,
  lastReference: null,
  evidenceCount: 0,
  ownerPersonId: null,
  ownerLinkedName: null,
};
const server = (url: string, init: { method?: string }) => {
  if (url.endsWith('/compliance-owners')) return { body: [{ personId: 'u1', name: 'Estates Lead' }] };
  if (url.endsWith('/owner') && init.method === 'POST') return { body: fire };
  if (url.endsWith('/compliance-pack')) return { body: {} };
  if (url.endsWith('/compliance/overview'))
    return {
      body: [
        {
          campusId: 'n',
          campusName: 'North Campus',
          overdue: 2,
          dueSoon: 1,
          current: 4,
          done: 0,
          retired: 0,
        },
        {
          campusId: 's',
          campusName: 'South Campus',
          overdue: 0,
          dueSoon: 3,
          current: 5,
          done: 1,
          retired: 0,
        },
      ],
    };
  if (url.endsWith('/evidence') && init.method === 'POST')
    return { status: 201, body: { ...fire, standing: 'CURRENT' } };
  if (url.endsWith('/evidence')) return { body: [] };
  if (url.endsWith('/compliance-items') && init.method === 'POST') return { status: 201, body: fire };
  if (url.endsWith('/compliance-items')) return { body: [fire] };
  return { status: 404, body: { code: 'not_found', detail: 'no' } };
};

describe('CompliancePage', () => {
  it('knows who sees and manages', () => {
    expect(canSeeCompliance(person('principal'))).toBe(true);
    expect(canSeeCompliance(person('teacher'))).toBe(false);
    expect(canManageCompliance(person('principal'))).toBe(false);
    expect(canManageCompliance(person('campus_admin'))).toBe(true);
  });

  it('shows what is overdue in words and lets the office add an item', async () => {
    const calls = stubFetch(server);
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <CompliancePage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText('Overdue')).toBeInTheDocument();
    expect(screen.getByText(/never done/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await user.type(screen.getByLabelText('What must be kept up to date'), 'Lift inspection');
    await user.type(screen.getByLabelText('Owner'), 'Estates head');
    await user.type(screen.getByLabelText('Repeats every (months)'), '6');
    await user.type(screen.getByLabelText('First due on'), '2027-01-15');
    await user.click(screen.getByRole('button', { name: 'Add to register' }));
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'POST')?.init.body))).toMatchObject({
      title: 'Lift inspection',
      ownerName: 'Estates head',
      repeatMonths: 6,
      firstDueOn: '2027-01-15',
    });
  });

  it('lets the principal record evidence but not add or retire', async () => {
    const calls = stubFetch(server);
    const user = userEvent.setup();
    renderWithApp(<CompliancePage me={person('principal')} campuses={campuses} selectedCampusId="n" />);
    expect(screen.queryByText('Add to the register')).not.toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: 'Open Fire certificate' }));
    expect(screen.queryByRole('button', { name: /Retire/ })).not.toBeInTheDocument();
    await user.type(await screen.findByLabelText('Date done for Fire certificate'), '2026-11-26');
    await user.type(screen.getByLabelText('Certificate or reference'), 'FS-114');
    await user.click(screen.getByRole('button', { name: 'Record evidence for Fire certificate' }));
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'POST')?.init.body))).toEqual({
      doneOn: '2026-11-26',
      reference: 'FS-114',
    });
  });
  it('downloads the evidence pack', async () => {
    const createObjectURL = vi.fn(() => 'blob:pack');
    Object.assign(URL, { createObjectURL, revokeObjectURL: vi.fn() });
    const calls = stubFetch(server);
    const user = userEvent.setup();
    renderWithApp(<CompliancePage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: 'Download evidence pack' }));
    await vi.waitFor(() => expect(createObjectURL).toHaveBeenCalled());
    expect(calls.some((c) => c.url.endsWith('/campuses/n/compliance-pack'))).toBe(true);
  });

  it('shows a group administrator how each campus stands', async () => {
    stubFetch(server);
    const two: Campus[] = [...campuses, { ...campuses[0]!, id: 's', code: 'S', name: 'South Campus' }];
    const group: Me = {
      ...person('group_admin'),
      roles: [{ roleKey: 'group_admin', scopeLevel: 'GROUP', scopeId: 't', scopeName: 'Nilgiri' }],
    };
    const { container } = renderWithApp(<CompliancePage me={group} campuses={two} selectedCampusId="n" />);
    expect(await screen.findByRole('heading', { name: 'All campuses' })).toBeInTheDocument();
    expect(screen.getByRole('rowheader', { name: 'South Campus' })).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });

  it('does not show the all-campuses table to the campus office', async () => {
    stubFetch(server);
    const two: Campus[] = [...campuses, { ...campuses[0]!, id: 's', code: 'S', name: 'South Campus' }];
    renderWithApp(<CompliancePage me={person('campus_admin')} campuses={two} selectedCampusId="n" />);
    await screen.findByText('Register');
    expect(screen.queryByRole('heading', { name: 'All campuses' })).not.toBeInTheDocument();
  });
  it('attaches a file to evidence and downloads one that is kept', async () => {
    Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:f'), revokeObjectURL: vi.fn() });
    const evidence = {
      id: 'e1',
      doneOn: '2026-11-01',
      reference: 'FS-1',
      note: null,
      validUntil: null,
      recordedBy: 'Asha',
      recordedAt: '2026-11-01T04:00:00Z',
      files: [{ id: 'f1', fileName: 'certificate.pdf', contentType: 'application/pdf', sizeBytes: 10 }],
    };
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/evidence/e1/files') && init.method === 'POST') return { status: 201, body: {} };
      if (url.endsWith('/evidence/e1/files/f1')) return { body: {} };
      if (url.endsWith('/evidence')) return { body: [evidence] };
      return server(url, init);
    });
    const user = userEvent.setup();
    renderWithApp(<CompliancePage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: /^Open / }));
    await user.click(await screen.findByRole('button', { name: 'Download certificate.pdf' }));
    await vi.waitFor(() => expect(calls.some((c) => c.url.endsWith('/evidence/e1/files/f1'))).toBe(true));
    const input = screen.getByLabelText(/Attach a file to the evidence of/);
    await user.upload(input, new File(['%PDF-1.4'], 'new.pdf', { type: 'application/pdf' }));
    await vi.waitFor(() =>
      expect(calls.some((c) => c.url.endsWith('/evidence/e1/files') && c.init.method === 'POST')).toBe(true),
    );
  });

  it('lets the office link a member of staff as the owner of an item', async () => {
    const calls = stubFetch(server);
    const user = userEvent.setup();
    renderWithApp(<CompliancePage me={person('campus_admin')} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: 'Open Fire certificate' }));
    const link = await screen.findByRole('button', { name: 'Link owner' });
    expect(link).toBeDisabled();
    await user.selectOptions(screen.getByLabelText(/Link the owner/), 'u1');
    await user.click(link);
    const post = calls.find((c) => c.url.endsWith('/owner'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({ personId: 'u1' });
  });
});

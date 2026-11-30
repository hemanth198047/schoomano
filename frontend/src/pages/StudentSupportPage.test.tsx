import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { StudentSupportPage, canSeeStudentSupport } from './StudentSupportPage';

const admin: Me = {
  personId: 'p1',
  displayName: 'Asha',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [{ roleKey: 'group_admin', scopeLevel: 'GROUP', scopeId: 't', scopeName: 'Nilgiri' }],
  children: [],
  policyVersion: 'test',
};
const teacher: Me = {
  ...admin,
  roles: [{ roleKey: 'teacher', scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' }],
};
const clerk: Me = {
  ...admin,
  roles: [{ roleKey: 'finance_officer', scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' }],
};
const counsellor: Me = {
  ...admin,
  roles: [{ roleKey: 'counsellor', scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' }],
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
const summary = (status: string) => ({
  id: 'c1',
  studentId: 'st1',
  studentName: 'Anaya Rao',
  category: 'WELLBEING',
  title: 'Settling in',
  status,
  reviewOn: '2026-11-01',
  reviewDue: status !== 'CLOSED',
  openedOn: '2026-10-01',
});

describe('StudentSupportPage', () => {
  it('limits the screen to the principal and administrators', async () => {
    expect(canSeeStudentSupport(admin)).toBe(true);
    expect(canSeeStudentSupport(teacher)).toBe(false);
    expect(canSeeStudentSupport(counsellor)).toBe(true);
    stubFetch(() => ({ body: structure }));
    renderWithApp(<StudentSupportPage me={clerk} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText('Not available')).toBeInTheDocument();
    expect(screen.queryByText('Open a case')).not.toBeInTheDocument();
  });

  it('opens a case, adds a note, and will not close without a reason', async () => {
    let status = 'OPEN';
    let goals: unknown[] = [];
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/goals') && init.method === 'POST') {
        goals = [
          {
            id: 'g1',
            goal: 'Read aloud unaided',
            targetOn: null,
            status: 'OPEN',
            outcomeNote: null,
            overdue: false,
            by: 'Asha',
            at: '2026-11-02T09:00:00Z',
          },
        ];
        return { body: {} };
      }
      if (url.endsWith('/notes') && init.method === 'POST') return { body: {} };
      if (url.endsWith('/status') && init.method === 'POST') {
        status = 'CLOSED';
        return { body: summary(status) };
      }
      if (url.includes('/support-cases/c1'))
        return {
          body: {
            summary: summary(status),
            closedReason: status === 'CLOSED' ? 'Settled well' : null,
            goals,
            referrals: [],
            files: [],
            notes: [
              {
                id: 'n1',
                body: 'Parent asked for a check-in',
                author: 'Asha Admin',
                at: '2026-10-01T09:00:00Z',
              },
            ],
          },
        };
      if (url.includes('/support-cases')) return { body: [summary(status)] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const { container } = renderWithApp(
      <StudentSupportPage me={admin} campuses={campuses} selectedCampusId="n" />,
    );
    await userEvent.click(await screen.findByRole('button', { name: "Open Anaya Rao's case" }));
    expect(await screen.findByText('Parent asked for a check-in')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    expect(screen.getByText('No goals yet.')).toBeInTheDocument();
    const addGoal = screen.getByRole('button', { name: 'Add goal' });
    expect(addGoal).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/New goal/), 'Read aloud unaided');
    await userEvent.click(addGoal);
    expect(await screen.findByRole('button', { name: 'End goal: Read aloud unaided' })).toBeInTheDocument();
    const goalPost = calls.find((c) => c.url.endsWith('/goals'))!;
    expect(JSON.parse(String(goalPost.init.body))).toEqual({ goal: 'Read aloud unaided' });
    await userEvent.type(screen.getByLabelText(/Add a note/), 'Called home');
    await userEvent.click(screen.getByRole('button', { name: 'Add note' }));
    expect(calls.some((c) => c.url.endsWith('/notes') && c.init.method === 'POST')).toBe(true);
    await userEvent.click(screen.getByRole('button', { name: 'Close case' }));
    const confirm = screen.getByRole('button', { name: 'Confirm closing' });
    expect(confirm).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/Why is it being closed/), 'Settled well');
    await userEvent.click(confirm);
    expect(await screen.findByText('Closed: Settled well')).toBeInTheDocument();
    const post = calls.find((c) => c.url.endsWith('/status'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({ status: 'CLOSED', reason: 'Settled well' });
  });

  it('lets a teacher raise a concern and see only a receipt, never the cases', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/students?')) {
        return {
          body: { students: [{ id: 'st1', schoolRef: 'A-1', displayName: 'Anaya Rao', guardians: 1 }] },
        };
      }
      if (url.endsWith('/support-concerns') && init.method === 'POST') return { body: { id: 'k1' } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<StudentSupportPage me={teacher} campuses={campuses} selectedCampusId="n" />);
    await user.type(await screen.findByLabelText(/Find the child/), 'Anaya');
    await user.click(screen.getByRole('button', { name: 'Search' }));
    await user.click(await screen.findByRole('button', { name: 'Choose Anaya Rao' }));
    const send = screen.getByRole('button', { name: 'Send concern' });
    expect(send).toBeDisabled();
    await user.type(screen.getByLabelText(/What have you noticed/), 'Has stopped eating lunch');
    await user.click(send);
    expect(
      await screen.findByText(/Your concern about Anaya Rao has gone to the principal/),
    ).toBeInTheDocument();
    expect(screen.queryByText('Cases')).not.toBeInTheDocument();
    const post = calls.find((c) => c.url.endsWith('/support-concerns'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      category: 'WELLBEING',
      description: 'Has stopped eating lunch',
    });
  });

  it('lets the principal take a concern on as a case or decline it with a reason', async () => {
    let open = [
      {
        id: 'k1',
        studentId: 'st1',
        studentName: 'Anaya Rao',
        category: 'WELLBEING',
        description: 'Has stopped eating lunch',
        raisedBy: 'Ravi',
        raisedAt: '2026-11-01T09:00:00Z',
        status: 'OPEN',
        caseId: null,
        handledNote: null,
      },
    ];
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/decline') && init.method === 'POST') {
        open = [];
        return { body: {} };
      }
      if (url.includes('/support-concerns')) return { body: open };
      if (url.includes('/support-cases')) return { body: [] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<StudentSupportPage me={admin} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText('Has stopped eating lunch')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: "Decline Anaya Rao's concern" }));
    const confirm = screen.getByRole('button', { name: 'Confirm decline for Anaya Rao' });
    expect(confirm).toBeDisabled();
    await user.type(screen.getByLabelText(/Reason for declining/), 'Already known');
    await user.click(confirm);
    expect(await screen.findByText('No concerns waiting')).toBeInTheDocument();
    const post = calls.find((c) => c.url.endsWith('/decline'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({ note: 'Already known' });
  });

  it('shows a counsellor what is referred to them, and lets a referral be added to a case', async () => {
    let referrals: unknown[] = [];
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/support-referrals?mine=true')) {
        return {
          body: [
            {
              id: 'r0',
              caseId: 'c1',
              studentId: 'st1',
              studentName: 'Anaya Rao',
              caseTitle: 'Settling in',
              kind: 'COUNSELLOR',
              target: 'Chitra Counsellor',
              reason: 'Withdrawn since the holidays',
              status: 'OPEN',
              at: '2026-11-02T09:00:00Z',
            },
          ],
        };
      }
      if (url.endsWith('/counsellors')) return { body: [{ id: 'c9', name: 'Chitra Counsellor' }] };
      if (url.endsWith('/referrals') && init.method === 'POST') {
        referrals = [
          {
            id: 'r1',
            kind: 'COUNSELLOR',
            counsellorId: 'c9',
            target: 'Chitra Counsellor',
            reason: 'Withdrawn and tearful in class',
            status: 'OPEN',
            outcomeNote: null,
            by: 'Asha',
            at: '2026-11-03T09:00:00Z',
            concludedAt: null,
            acceptedAt: null,
          },
        ];
        return { body: {} };
      }
      if (url.includes('/support-concerns')) return { body: [] };
      if (url.includes('/support-cases/c1'))
        return {
          body: { summary: summary('OPEN'), closedReason: null, goals: [], notes: [], referrals, files: [] },
        };
      if (url.includes('/support-cases')) return { body: [summary('OPEN')] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <StudentSupportPage me={counsellor} campuses={campuses} selectedCampusId="n" />,
    );
    expect(await screen.findByText('Referred to you')).toBeInTheDocument();
    expect(screen.getByText('Withdrawn since the holidays')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: "Open Anaya Rao's referral" }));
    expect(await screen.findByText('No referrals yet.')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    const add = screen.getByRole('button', { name: 'Add referral' });
    expect(add).toBeDisabled();
    await user.selectOptions(await screen.findByLabelText(/^Counsellor/), 'c9');
    await user.type(screen.getByLabelText(/Why the referral/), 'Withdrawn and tearful in class');
    await user.click(add);
    expect(
      await screen.findByRole('button', { name: 'End referral to Chitra Counsellor' }),
    ).toBeInTheDocument();
    const post = calls.find((c) => c.url.endsWith('/referrals'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      kind: 'COUNSELLOR',
      counsellorId: 'c9',
      reason: 'Withdrawn and tearful in class',
    });
  });

  it('lets the named counsellor accept a referral, or decline it with a reason', async () => {
    let status = 'OPEN';
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/counsellors')) return { body: [] };
      if (url.endsWith('/accept') && init.method === 'POST') {
        status = 'ACCEPTED';
        return { body: {} };
      }
      if (url.endsWith('/decline') && init.method === 'POST') return { body: {} };
      if (url.includes('/support-referrals?mine=true')) return { body: [] };
      if (url.includes('/support-concerns')) return { body: [] };
      if (url.includes('/support-cases/c1'))
        return {
          body: {
            summary: summary('OPEN'),
            closedReason: null,
            goals: [],
            notes: [],
            files: [],
            referrals: [
              {
                id: 'r1',
                kind: 'COUNSELLOR',
                counsellorId: 'p1',
                target: 'Chitra Counsellor',
                reason: 'Withdrawn since the holidays',
                status,
                outcomeNote: null,
                by: 'Asha',
                at: '2026-11-03T09:00:00Z',
                concludedAt: null,
                acceptedAt: status === 'ACCEPTED' ? '2026-11-04T09:00:00Z' : null,
              },
            ],
          },
        };
      if (url.includes('/support-cases')) return { body: [summary('OPEN')] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<StudentSupportPage me={counsellor} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: "Open Anaya Rao's case" }));
    await user.click(await screen.findByRole('button', { name: 'Decline this referral' }));
    const confirm = screen.getByRole('button', { name: 'Confirm decline' });
    expect(confirm).toBeDisabled();
    await user.type(screen.getByLabelText(/Why are you declining/), 'Not my campus');
    await user.click(confirm);
    const decline = calls.find((c) => c.url.endsWith('/decline'))!;
    expect(JSON.parse(String(decline.init.body))).toEqual({ note: 'Not my campus' });
    await user.click(await screen.findByRole('button', { name: 'Accept this referral' }));
    expect(calls.some((c) => c.url.endsWith('/accept'))).toBe(true);
    expect(await screen.findByText('Accepted')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Accept this referral' })).not.toBeInTheDocument();
  });

  it('needs a reason of at least five characters to withdraw a referral', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/counsellors')) return { body: [] };
      if (url.endsWith('/end') && init.method === 'POST') return { body: {} };
      if (url.includes('/support-concerns')) return { body: [] };
      if (url.includes('/support-cases/c1'))
        return {
          body: {
            summary: summary('OPEN'),
            closedReason: null,
            goals: [],
            notes: [],
            files: [],
            referrals: [
              {
                id: 'r1',
                kind: 'EXTERNAL',
                counsellorId: null,
                target: 'Child guidance clinic',
                reason: 'Needs an assessment we cannot give',
                status: 'OPEN',
                outcomeNote: null,
                by: 'Asha',
                at: '2026-11-03T09:00:00Z',
                concludedAt: null,
                acceptedAt: null,
              },
            ],
          },
        };
      if (url.includes('/support-cases')) return { body: [summary('OPEN')] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<StudentSupportPage me={admin} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: "Open Anaya Rao's case" }));
    await user.click(await screen.findByRole('button', { name: 'End referral to Child guidance clinic' }));
    const withdraw = screen.getByRole('button', { name: 'Withdraw this referral' });
    expect(withdraw).toBeDisabled();
    await user.type(screen.getByLabelText(/How did it end/), 'No longer needed');
    await user.click(withdraw);
    const post = calls.find((c) => c.url.endsWith('/end'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({ status: 'WITHDRAWN', note: 'No longer needed' });
  });

  it('keeps a file with a case and downloads one that is kept', async () => {
    Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:f'), revokeObjectURL: vi.fn() });
    const kept = {
      id: 'f1',
      fileName: 'report.pdf',
      contentType: 'application/pdf',
      sizeBytes: 10,
      by: 'Asha',
      at: '2026-11-03T09:00:00Z',
    };
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/counsellors')) return { body: [] };
      if (url.endsWith('/support-cases/c1/files') && init.method === 'POST') return { status: 201, body: {} };
      if (url.endsWith('/support-cases/c1/files/f1')) return { body: {} };
      if (url.includes('/support-concerns')) return { body: [] };
      if (url.includes('/support-cases/c1'))
        return {
          body: {
            summary: summary('OPEN'),
            closedReason: null,
            goals: [],
            notes: [],
            referrals: [],
            files: [kept],
          },
        };
      if (url.includes('/support-cases')) return { body: [summary('OPEN')] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<StudentSupportPage me={admin} campuses={campuses} selectedCampusId="n" />);
    await user.click(await screen.findByRole('button', { name: "Open Anaya Rao's case" }));
    await user.click(await screen.findByRole('button', { name: 'Download report.pdf' }));
    await vi.waitFor(() =>
      expect(calls.some((c) => c.url.endsWith('/support-cases/c1/files/f1'))).toBe(true),
    );
    await user.upload(
      screen.getByLabelText(/Keep a file with this case/),
      new File(['%PDF-1.4'], 'new.pdf', { type: 'application/pdf' }),
    );
    await vi.waitFor(() =>
      expect(calls.some((c) => c.url.endsWith('/support-cases/c1/files') && c.init.method === 'POST')).toBe(
        true,
      ),
    );
  });
});

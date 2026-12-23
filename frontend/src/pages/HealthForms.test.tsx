import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Me } from '../api/types';
import { renderWithApp, stubFetch } from '../test/render';
import { GuardianHealthForm, NurseHealthForms, type HealthForm } from './HealthForms';

const guardian: Me = {
  personId: 'g1',
  displayName: 'Meera',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [],
  children: [{ studentId: 's1', displayName: 'Anaya', schoolRef: 'A1', capabilities: ['GIVE_CONSENT'] }],
  policyVersion: 'test',
};

const form = (over: Partial<HealthForm>): HealthForm => ({
  id: 'f1',
  studentId: 's1',
  studentName: 'Anaya',
  bloodGroup: null,
  allergies: 'Dust mites',
  conditions: null,
  medicines: null,
  status: 'PENDING',
  submittedAt: '2027-01-11T08:00:00Z',
  submittedBy: 'Meera',
  reviewedBy: null,
  reviewedAt: null,
  reviewNote: null,
  ...over,
});

describe('health forms', () => {
  it('lets a guardian send details and shows what the nurse decided', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/health-forms') && init.method === 'POST') return { status: 201, body: form({}) };
      return { body: [form({ id: 'f0', status: 'DECLINED', reviewNote: 'Please bring the report' })] };
    });
    renderWithApp(<GuardianHealthForm me={guardian} />);
    expect(await screen.findByText('Nurse’s note: Please bring the report')).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('Allergies'), 'Dust mites');
    await userEvent.click(screen.getByRole('button', { name: 'Send to the nurse' }));
    expect(await screen.findByText('Sent. The school nurse will look at it.')).toBeInTheDocument();
    const post = calls.find((c) => c.init.method === 'POST');
    expect(JSON.parse(String(post?.init.body))).toEqual({ allergies: 'Dust mites' });
  });

  it('shows the reason when a second form is refused', async () => {
    stubFetch((_url, init) =>
      init.method === 'POST'
        ? {
            status: 409,
            body: {
              code: 'form_rejected',
              detail: 'A form for this child is already waiting for the nurse.',
            },
          }
        : { body: [] },
    );
    renderWithApp(<GuardianHealthForm me={guardian} />);
    await userEvent.type(await screen.findByLabelText('Conditions'), 'Eczema');
    await userEvent.click(screen.getByRole('button', { name: 'Send to the nurse' }));
    expect(await screen.findByText(/already waiting for the nurse/)).toBeInTheDocument();
  });

  it('lets the nurse add a form to the record or decline it with a reason', async () => {
    const calls = stubFetch((_url, init) => {
      if (init.method === 'POST') return { body: form({ status: 'ACCEPTED' }) };
      return { body: [form({})] };
    });
    renderWithApp(<NurseHealthForms yearId="y1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Decline the form for Anaya' }));
    const decline = screen.getByRole('button', { name: 'Decline form' });
    expect(decline).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/Reason for declining/), 'Please bring the report');
    await userEvent.click(decline);
    expect(JSON.parse(String(calls.find((c) => c.url.endsWith('/decline'))?.init.body))).toEqual({
      reason: 'Please bring the report',
    });
    await userEvent.click(await screen.findByRole('button', { name: 'Add to the record for Anaya' }));
    expect(calls.some((c) => c.url.endsWith('/health-forms/f1/accept'))).toBe(true);
  });
});

import { fireEvent, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { Campus, Me } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { FeesPage, canManageFees, isFeeStaff, payingChildren } from './FeesPage';

const base: Me = {
  personId: 'p1',
  displayName: 'Finn',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [{ roleKey: 'finance_officer', scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'North' }],
  children: [],
  policyVersion: 'test',
};
const parent: Me = {
  ...base,
  roles: [],
  children: [
    {
      studentId: 'st1',
      displayName: 'Fiona',
      schoolRef: 'S1',
      capabilities: ['PAY_FEES', 'RECEIVE_NOTICES'],
    },
    { studentId: 'st2', displayName: 'Noah', schoolRef: 'S2', capabilities: ['RECEIVE_NOTICES'] },
  ],
};
const campuses: Campus[] = [
  { id: 'n', code: 'N', name: 'North Campus', timeZone: 'Asia/Kolkata', status: 'ACTIVE', legalEntity: 'X' },
];
const invoice = {
  id: 'i1',
  number: 'INV-2026-27-000001',
  status: 'ISSUED',
  studentId: 'st1',
  studentName: 'Fiona Synthetic',
  dueOn: '2099-04-30',
  totalPaise: 3000000,
  paidPaise: 500000,
  overdue: false,
};
const structure = {
  campusId: 'n',
  campusName: 'North',
  years: [],
  year: { id: 'y1', label: '2026-27', startsOn: '2026-04-01', endsOn: '2027-03-31', status: 'ACTIVE' },
  calendar: [],
  programmes: [],
};

describe('FeesPage', () => {
  it('knows who sees the office screens and who may manage', () => {
    expect(isFeeStaff(base)).toBe(true);
    expect(canManageFees(base)).toBe(true);
    expect(isFeeStaff(parent)).toBe(false);
    expect(payingChildren(parent).map((c) => c.studentId)).toEqual(['st1']);
  });

  it('shows a parent only the children they can pay for, and pays through the sandbox with an idempotency key', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/students/st1/invoices')) return { body: [invoice] };
      if (url.endsWith('/pay') && init.method === 'POST')
        return {
          status: 201,
          body: {
            paymentId: 'p',
            orderId: 'order_1',
            amountPaise: 2500000,
            provider: 'sandbox',
            sandbox: true,
          },
        };
      if (url.endsWith('/sandbox/complete')) return { body: { outcome: 'APPLIED' } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const { container } = renderWithApp(<FeesPage me={parent} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText('INV-2026-27-000001')).toBeInTheDocument();
    expect(screen.queryByText('Noah')).not.toBeInTheDocument();
    expect(screen.getByText(/₹5,000\.00 paid of ₹30,000\.00/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(screen.getByRole('button', { name: /Pay ₹25,000\.00 for INV-2026-27-000001/ }));
    expect(await screen.findByText('Test payment of ₹25,000.00 recorded.')).toBeInTheDocument();
    const pay = calls.find((c) => c.url.endsWith('/pay'))!;
    expect(new Headers(pay.init.headers).get('Idempotency-Key')).toMatch(/^web-/);
  });

  it('lets the office record a counter payment, in rupees turned into paise', async () => {
    const detail = {
      invoice,
      lines: [{ description: 'Tuition', amountPaise: 3000000 }],
      payments: [],
      refunds: [],
    };
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/fees/reconciliation'))
        return { body: { days: [], exceptions: [], collectedPaise: 0 } };
      if (url.endsWith('/payments/offline') && init.method === 'POST') return { status: 201, body: detail };
      if (url.endsWith('/invoices/i1')) return { body: detail };
      if (url.includes('/invoices')) return { body: [invoice] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const { container } = renderWithApp(<FeesPage me={base} campuses={campuses} selectedCampusId="n" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Open INV-2026-27-000001' }));
    const record = await screen.findByRole('button', { name: 'Record payment' });
    expect(record).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/^Amount \(₹\)/), '1,250.50');
    expect(record).toBeEnabled();
    await userEvent.selectOptions(screen.getByLabelText(/^Method/), 'CHEQUE');
    expect(record).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/^Reference/), '000123');
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(record);
    expect(await screen.findByText('Recorded ₹1,250.50.')).toBeInTheDocument();
    const post = calls.find((c) => c.url.endsWith('/payments/offline'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      amountPaise: 125050,
      method: 'CHEQUE',
      reference: '000123',
    });
  });
  it('lets the office refund part of a payment and shows what went back', async () => {
    const paid = {
      invoice: { ...invoice, status: 'PARTIALLY_PAID', paidPaise: 500000 },
      lines: [{ description: 'Tuition', amountPaise: 3000000 }],
      payments: [
        {
          id: 'pay1',
          amountPaise: 500000,
          method: 'CASH',
          status: 'SUCCEEDED',
          reference: null,
          createdAt: '2026-12-01T05:00:00Z',
          completedAt: '2026-12-01T05:00:00Z',
          refundedPaise: 100000,
        },
      ],
      refunds: [
        {
          id: 'r0',
          paymentId: 'pay1',
          amountPaise: 100000,
          method: 'CASH',
          reference: null,
          reason: 'Fee waived',
          by: 'Asha Rao',
          at: '2026-12-02T05:00:00Z',
        },
      ],
    };
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/fees/reconciliation'))
        return { body: { days: [], exceptions: [], collectedPaise: 0 } };
      if (url.endsWith('/payments/pay1/receipt.pdf')) return { body: 'pdf' };
      if (url.endsWith('/payments/pay1/refunds') && init.method === 'POST')
        return { status: 201, body: paid };
      if (url.endsWith('/invoices/i1')) return { body: paid };
      if (url.includes('/invoices')) return { body: [invoice] };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const { container } = renderWithApp(<FeesPage me={base} campuses={campuses} selectedCampusId="n" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Open INV-2026-27-000001' }));
    expect(await screen.findByText(/Fee waived/)).toBeInTheDocument();
    const made: Blob[] = [];
    Object.assign(URL, {
      createObjectURL: (b: Blob) => {
        made.push(b);
        return 'blob:receipt';
      },
      revokeObjectURL: () => undefined,
    });
    await userEvent.click(screen.getByRole('button', { name: /Receipt for ₹5,000\.00 payment/ }));
    await vi.waitFor(() => expect(made).toHaveLength(1));
    expect(calls.some((c) => c.url.endsWith('/payments/pay1/receipt.pdf'))).toBe(true);
    await userEvent.click(screen.getByRole('button', { name: /Refund ₹5,000\.00 payment/ }));
    expect(screen.getByLabelText(/^Refund amount/)).toHaveValue('4000.00');
    const record = screen.getByRole('button', { name: 'Record refund' });
    expect(record).toBeDisabled();
    await userEvent.clear(screen.getByLabelText(/^Refund amount/));
    await userEvent.type(screen.getByLabelText(/^Refund amount/), '1,500');
    await userEvent.selectOptions(screen.getByLabelText(/^Refund method/), 'BANK_TRANSFER');
    await userEvent.type(screen.getByLabelText(/^Reason for refund/), 'Child left');
    expect(record).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/^Refund reference/), 'UTR99');
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(record);
    expect(await screen.findByText('Refunded ₹1,500.00.')).toBeInTheDocument();
    const post = calls.find((c) => c.url.endsWith('/payments/pay1/refunds'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      amountPaise: 150000,
      method: 'BANK_TRANSFER',
      reference: 'UTR99',
      reason: 'Child left',
    });
  });

  it('saves a grade fee plan and issues a class invoice from it', async () => {
    const withGrades = {
      ...structure,
      programmes: [
        {
          id: 'pr',
          code: 'CBSE',
          name: 'CBSE',
          board: 'CBSE',
          boardDetail: null,
          subjects: [],
          terms: [],
          grades: [
            {
              id: 'g7',
              code: '7',
              name: 'Grade 7',
              ordinal: 7,
              sections: [{ id: 's7a', code: 'A', capacity: null }],
            },
          ],
        },
      ],
    };
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: withGrades };
      if (url.endsWith('/fee-heads'))
        return { body: [{ id: 'h1', code: 'TUI', name: 'Tuition', status: 'ACTIVE' }] };
      if (url.endsWith('/fee-plan') && init.method === 'PUT') return { body: {} };
      if (url.endsWith('/fee-plans'))
        return {
          body: [
            {
              gradeLevelId: 'g7',
              grade: 'Grade 7',
              lines: [{ feeHeadId: 'h1', head: 'Tuition', amountPaise: 4500000 }],
            },
          ],
        };
      if (url.endsWith('/invoices/bulk')) return { status: 201, body: { created: 3, skipped: 0 } };
      if (url.includes('/invoices')) return { body: [] };
      if (url.includes('/reconciliation')) return { body: { days: [], exceptions: [], collectedPaise: 0 } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<FeesPage me={base} campuses={campuses} selectedCampusId="n" />);
    await user.selectOptions(await screen.findByLabelText('Plan for grade'), 'g7');
    expect(screen.getByLabelText('Amount 1 (₹)')).toHaveValue('45000');
    await user.clear(screen.getByLabelText('Amount 1 (₹)'));
    await user.type(screen.getByLabelText('Amount 1 (₹)'), '48000');
    await user.click(screen.getByRole('button', { name: 'Save plan' }));
    const put = calls.find((c) => c.init.method === 'PUT')!;
    expect(JSON.parse(String(put.init.body))).toEqual({ lines: [{ feeHeadId: 'h1', amountPaise: 4800000 }] });

    const form = screen.getByRole('form', { name: 'Issue invoices to a class' });
    await user.selectOptions(within(form).getByLabelText(/^Class/), 's7a');
    await user.click(await within(form).findByLabelText(/Use the fee plan for Grade 7/));
    expect(within(form).queryByLabelText(/Amount per child/)).not.toBeInTheDocument();
    await user.type(within(form).getByLabelText(/^Due on/), '2099-06-30');
    await user.click(within(form).getByRole('button', { name: 'Issue invoices' }));
    const bulk = calls.find((c) => c.url.endsWith('/invoices/bulk'))!;
    expect(JSON.parse(String(bulk.init.body)).lines).toEqual([
      { feeHeadId: 'h1', description: 'Tuition', amountPaise: 4500000 },
    ]);
  });
  it('adds a concession for a child and ends it', async () => {
    let ended = false;
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/students?'))
        return {
          body: {
            students: [{ id: 'st1', displayName: 'Fiona Synthetic', gradeName: 'Grade 7', sectionCode: 'A' }],
            total: 1,
          },
        };
      if (url.endsWith('/fee-concessions') && init.method === 'POST')
        return { status: 201, body: { id: 'c1' } };
      if (url.endsWith('/fee-concessions'))
        return {
          body: [
            {
              id: 'c1',
              head: null,
              kind: 'PERCENT',
              percent: 25,
              amountPaise: null,
              reason: 'Staff child',
              by: 'Finn',
              createdAt: '2026-12-01T05:00:00Z',
              endedAt: ended ? '2026-12-01T06:00:00Z' : null,
            },
          ],
        };
      if (url.endsWith('/fee-concessions/c1/end')) {
        ended = true;
        return { body: { status: 'ENDED' } };
      }
      if (url.endsWith('/fee-heads')) return { body: [] };
      if (url.endsWith('/fee-plans')) return { body: [] };
      if (url.includes('/invoices')) return { body: [] };
      if (url.includes('/reconciliation')) return { body: { days: [], exceptions: [], collectedPaise: 0 } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<FeesPage me={base} campuses={campuses} selectedCampusId="n" />);
    await user.type(await screen.findByLabelText(/Find a child for a concession/), 'Fiona');
    await user.click(screen.getByRole('form', { name: 'Concession child search' }).querySelector('button')!);
    await user.click(await screen.findByRole('button', { name: 'Concessions for Fiona Synthetic' }));
    expect(await screen.findByText(/25% off every fee head/)).toBeInTheDocument();
    await user.type(screen.getByLabelText(/Percentage off/), '10');
    await user.type(screen.getByLabelText(/^Reason/), 'Sibling in school');
    await user.click(screen.getByRole('button', { name: 'Add concession' }));
    const post = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/fee-concessions'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      kind: 'PERCENT',
      percent: 10,
      reason: 'Sibling in school',
    });
    await user.click(screen.getByRole('button', { name: 'End concession: Staff child' }));
    expect(await screen.findByText('ended')).toBeInTheDocument();
  });
  it('sets a late fee, shows what is overdue and charges it', async () => {
    let charged = false;
    const rule = { feeHeadId: 'h1', head: 'Late fee', graceDays: 7, amountPaise: 50000 };
    const calls = stubFetch((url, init) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.endsWith('/fee-late-rule') && init.method === 'PUT') return { body: { rule } };
      if (url.endsWith('/fee-late-rule')) return { body: { rule: init.method === 'DELETE' ? null : rule } };
      if (url.endsWith('/late-fees') && init.method === 'POST') {
        charged = true;
        return { status: 201, body: { charged: 2, totalPaise: 100000 } };
      }
      if (url.endsWith('/late-fees'))
        return {
          body: charged
            ? []
            : [
                {
                  invoiceId: 'i1',
                  number: 'INV-2026-27-000001',
                  studentName: 'Fiona Synthetic',
                  dueOn: '2026-10-31',
                  outstandingPaise: 4500000,
                },
              ],
        };
      if (url.endsWith('/fee-heads'))
        return { body: [{ id: 'h1', code: 'LATE', name: 'Late fee', status: 'ACTIVE' }] };
      if (url.endsWith('/fee-plans')) return { body: [] };
      if (url.includes('/invoices')) return { body: [] };
      if (url.includes('/reconciliation')) return { body: { days: [], exceptions: [], collectedPaise: 0 } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<FeesPage me={base} campuses={campuses} selectedCampusId="n" />);
    expect(await screen.findByText(/once an invoice is 7 days past due/)).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText('Late fee head'), 'h1');
    await user.clear(screen.getByLabelText('Days of grace'));
    await user.type(screen.getByLabelText('Days of grace'), '10');
    await user.type(screen.getByLabelText('Late fee (₹)'), '500');
    await user.click(screen.getByRole('button', { name: 'Save late fee' }));
    const put = calls.find((c) => c.init.method === 'PUT' && c.url.endsWith('/fee-late-rule'))!;
    expect(JSON.parse(String(put.init.body))).toEqual({ feeHeadId: 'h1', graceDays: 10, amountPaise: 50000 });
    expect(await screen.findByText(/INV-2026-27-000001, Fiona Synthetic/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Charge 1 late fee' }));
    expect(await screen.findByText(/Charged 2 late fees/)).toBeInTheDocument();
    expect(await screen.findByText(/No invoices are overdue/)).toBeInTheDocument();
  });
  it('issues a class in monthly instalments', async () => {
    const graded = {
      ...structure,
      programmes: [
        {
          id: 'pr',
          code: 'CBSE',
          name: 'CBSE',
          board: 'CBSE',
          boardDetail: null,
          subjects: [],
          terms: [],
          grades: [
            {
              id: 'g7',
              code: '7',
              name: 'Grade 7',
              ordinal: 7,
              sections: [{ id: 's7a', code: 'A', capacity: null }],
            },
          ],
        },
      ],
    };
    const calls = stubFetch((url) => {
      if (url.includes('/academic-structure')) return { body: graded };
      if (url.endsWith('/invoices/bulk'))
        return { status: 201, body: { created: 3, skipped: 0, waived: 0, instalments: 4 } };
      if (url.endsWith('/fee-heads')) return { body: [] };
      if (url.endsWith('/fee-plans')) return { body: [] };
      if (url.includes('/invoices')) return { body: [] };
      if (url.includes('/reconciliation')) return { body: { days: [], exceptions: [], collectedPaise: 0 } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<FeesPage me={base} campuses={campuses} selectedCampusId="n" />);
    const form = await screen.findByRole('form', { name: 'Issue invoices to a class' });
    await user.selectOptions(within(form).getByLabelText(/^Class/), 's7a');
    await user.type(within(form).getByLabelText(/^What is it for/), 'Term fee');
    await user.type(within(form).getByLabelText(/^Amount per child/), '40000');
    await user.type(within(form).getByLabelText(/^Due on/), '2099-06-30');
    await user.selectOptions(within(form).getByLabelText(/^Pay in/), '4');
    await user.click(within(form).getByRole('button', { name: 'Issue invoices' }));
    const bulk = calls.find((c) => c.url.endsWith('/invoices/bulk'))!;
    expect(JSON.parse(String(bulk.init.body))).toMatchObject({ instalments: 4, dueOn: '2099-06-30' });
  });
  it('downloads the payments ledger for the chosen dates', async () => {
    const createObjectURL = vi.fn(() => 'blob:ledger');
    Object.assign(URL, { createObjectURL, revokeObjectURL: vi.fn() });
    const calls = stubFetch((url) => {
      if (url.includes('/academic-structure')) return { body: structure };
      if (url.includes('/fees/ledger')) return { body: 'date,time\r\n' };
      if (url.endsWith('/fee-heads')) return { body: [] };
      if (url.endsWith('/fee-plans')) return { body: [] };
      if (url.includes('/invoices')) return { body: [] };
      if (url.includes('/reconciliation')) return { body: { days: [], exceptions: [], collectedPaise: 0 } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<FeesPage me={base} campuses={campuses} selectedCampusId="n" />);
    fireEvent.change(await screen.findByLabelText('From'), { target: { value: '2026-11-01' } });
    fireEvent.change(screen.getByLabelText('To'), { target: { value: '2026-11-30' } });
    await user.click(screen.getByRole('button', { name: 'Download payments for these dates' }));
    await vi.waitFor(() => expect(createObjectURL).toHaveBeenCalled());
    expect(calls.some((c) => c.url.endsWith('/fees/ledger?from=2026-11-01&to=2026-11-30'))).toBe(true);
  });
});

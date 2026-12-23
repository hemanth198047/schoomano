import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { StaffMember } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { MyPayslips, ProfileCorrection } from './StaffPay';

const left: StaffMember = {
  personId: 'p1',
  name: 'Gita Rao',
  employeeNo: 'E1',
  designation: 'Teacher',
  department: null,
  employmentType: 'FULL_TIME',
  joinedOn: '2020-04-01',
  status: 'LEFT',
  leftOn: '2026-11-30',
};

describe('StaffPay', () => {
  it('lists paid months and opens a payslip', async () => {
    stubFetch(() => ({
      body: [
        {
          id: 's1',
          name: 'Gita Rao',
          employeeNo: 'E1',
          designation: 'Teacher',
          campus: 'North Campus',
          month: '2026-10',
          basicPaise: 4000000,
          allowancesPaise: 500000,
          deductionsPaise: 200000,
          netPaise: 4300000,
          paidOn: '2026-11-01',
          note: null,
        },
      ],
    }));
    const { container } = renderWithApp(<MyPayslips />);
    await userEvent.click(await screen.findByRole('button', { name: 'Payslip for 2026-10' }));
    expect(screen.getByRole('table', { name: /Pay for 2026-10/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Print this payslip' })).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });

  it('shows nothing when there are no paid months', async () => {
    stubFetch(() => ({ body: [] }));
    const { container } = renderWithApp(<MyPayslips />);
    await new Promise((r) => setTimeout(r, 20));
    expect(container.textContent).toBe('');
  });

  it('corrects the record of someone who has left, with a reason', async () => {
    const calls = stubFetch(() => ({ body: { designation: 'Senior Teacher' } }));
    renderWithApp(<ProfileCorrection campusId="c" staff={[left]} onSaved={() => undefined} />);
    const save = screen.getByRole('button', { name: 'Save correction' });
    expect(save).toBeDisabled();
    await userEvent.clear(screen.getByLabelText('Designation'));
    await userEvent.type(screen.getByLabelText('Designation'), 'Senior Teacher');
    await userEvent.type(screen.getByLabelText('Reason for the correction'), 'Promotion recorded late');
    await userEvent.click(save);
    const put = calls.find((c) => c.init.method === 'PUT')!;
    expect(put.url).toContain('/staff/p1/profile');
    expect(JSON.parse(String(put.init.body))).toMatchObject({
      designation: 'Senior Teacher',
      employmentType: 'FULL_TIME',
      reason: 'Promotion recorded late',
    });
    expect(await screen.findByText('Saved.')).toBeInTheDocument();
  });
});

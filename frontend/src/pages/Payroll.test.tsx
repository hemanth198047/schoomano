import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { StaffMember } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { Payroll } from './Payroll';

const staff: StaffMember[] = [
  {
    personId: 'p1',
    name: 'Ravi Teacher',
    employeeNo: 'E1',
    designation: 'Teacher',
    department: null,
    employmentType: 'FULL_TIME',
    joinedOn: '2020-04-01',
    status: 'ACTIVE',
    leftOn: null,
  },
];
const entry = {
  id: 'e1',
  personId: 'p1',
  name: 'Ravi Teacher',
  month: '2026-12',
  basicPaise: 4000000,
  allowancesPaise: 500000,
  deductionsPaise: 200000,
  netPaise: 4300000,
  note: null,
  status: 'DRAFT',
  paidOn: null,
};

describe('Payroll', () => {
  it('saves pay for a month and marks a draft paid', async () => {
    const calls = stubFetch((_url, init) => {
      if (init.method === 'PUT' || init.method === 'POST') return { body: entry };
      return { body: { month: '2026-12', people: 1, netPaise: 4300000, paid: 0, entries: [entry] } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(<Payroll campusId="c" staff={staff} thisMonth="2026-12" />);
    expect(await screen.findByText(/net ₹43,000.00/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await user.type(screen.getByLabelText('Basic pay (₹)'), '40000');
    await user.type(screen.getByLabelText(/Deductions/), '2000.50');
    await user.click(screen.getByRole('button', { name: 'Save pay' }));
    const put = calls.find((c) => c.init.method === 'PUT');
    expect(put?.url).toContain('/staff/p1/payroll/2026-12');
    expect(JSON.parse(String(put?.init.body))).toEqual({
      basicPaise: 4000000,
      allowancesPaise: 0,
      deductionsPaise: 200050,
    });
    await user.click(screen.getByRole('button', { name: 'Mark Ravi Teacher paid' }));
    expect(calls.some((c) => c.url.endsWith('/payroll/e1/paid'))).toBe(true);
  });
});

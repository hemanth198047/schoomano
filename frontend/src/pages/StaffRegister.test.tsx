import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { StaffRegister } from './StaffRegister';

describe('StaffRegister', () => {
  it('marks the day, defaults approved leave to on leave and shows a refusal in words', async () => {
    let refuse = true;
    const calls = stubFetch((url, init) => {
      if (url.includes('/summary'))
        return {
          body: [{ personId: 'p1', name: 'Ravi', present: 3, late: 1, halfDays: 0, absent: 0, onLeave: 2 }],
        };
      if (init.method === 'PUT') {
        if (refuse) {
          refuse = false;
          return {
            status: 409,
            body: { code: 'attendance_rejected', detail: 'That day is approved leave.' },
          };
        }
        return { body: { saved: 2 } };
      }
      return {
        body: [
          {
            personId: 'p1',
            name: 'Ravi',
            designation: 'Teacher',
            status: null,
            note: null,
            approvedLeave: false,
          },
          {
            personId: 'p2',
            name: 'Sunita',
            designation: 'Teacher',
            status: null,
            note: null,
            approvedLeave: true,
          },
        ],
      };
    });
    renderWithApp(<StaffRegister campusId="c1" today="2027-01-11" />);
    expect(await screen.findByLabelText('Mark for Sunita')).toHaveValue('ON_LEAVE');
    expect(screen.getByText(/3 present, 1 late/)).toBeInTheDocument();
    await userEvent.selectOptions(screen.getByLabelText('Mark for Ravi'), 'LATE');
    await userEvent.click(screen.getByRole('button', { name: 'Save register' }));
    expect(await screen.findByText('That day is approved leave.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Save register' }));
    expect(await screen.findByText('Saved 2 marks.')).toBeInTheDocument();
    const put = calls.filter((c) => c.init.method === 'PUT').pop();
    expect(JSON.parse(String(put?.init.body))).toEqual({
      date: '2027-01-11',
      marks: [
        { personId: 'p1', status: 'LATE' },
        { personId: 'p2', status: 'ON_LEAVE' },
      ],
    });
  });
});

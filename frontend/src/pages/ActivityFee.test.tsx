import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { ActivityFee } from './ActivityFee';

describe('ActivityFee', () => {
  it('saves the fee in paise and tells the office when it is fixed', async () => {
    const calls = stubFetch((_url, init) =>
      init.method === 'PATCH'
        ? {
            status: 409,
            body: {
              code: 'fee_fixed',
              detail: 'Members have been invoiced, so the fee can no longer change.',
            },
          }
        : { body: {} },
    );
    renderWithApp(
      <ActivityFee
        activityId="a1"
        feePaise={0}
        canSet
        canBill={false}
        today="2027-01-11"
        onChanged={vi.fn()}
      />,
    );
    expect(screen.getByText('No fee')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Invoice members' })).not.toBeInTheDocument();
    await userEvent.type(screen.getByLabelText(/Fee in rupees/), '1500.50');
    await userEvent.click(screen.getByRole('button', { name: 'Save fee' }));
    expect(await screen.findByText(/can no longer change/)).toBeInTheDocument();
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'PATCH')?.init.body))).toEqual({
      feePaise: 150050,
    });
  });

  it('lets finance invoice the members and reports who was skipped', async () => {
    const calls = stubFetch(() => ({ body: { invoiced: 2, alreadyInvoiced: 1, totalPaise: 300000 } }));
    renderWithApp(
      <ActivityFee
        activityId="a1"
        feePaise={150000}
        canSet={false}
        canBill
        today="2027-01-11"
        onChanged={vi.fn()}
      />,
    );
    expect(screen.queryByRole('form', { name: 'Set the fee' })).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Invoice members' }));
    expect(await screen.findByText(/Invoiced 2 members/)).toBeInTheDocument();
    expect(JSON.parse(String(calls[0]?.init.body))).toEqual({ dueOn: '2027-01-11' });
  });
});

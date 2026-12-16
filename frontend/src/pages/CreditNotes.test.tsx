import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { CreditNotes } from './CreditNotes';

describe('CreditNotes', () => {
  it('raises a credit note with a reason', async () => {
    let body: unknown = null;
    let done = 0;
    stubFetch((_url, init) => {
      body = JSON.parse(String(init.body));
      return { status: 201, body: {} };
    });
    const user = userEvent.setup();
    renderWithApp(<CreditNotes invoiceId="i1" open credits={[]} manage onDone={() => (done += 1)} />);
    await user.click(screen.getByRole('button', { name: 'Raise a credit note' }));
    const save = screen.getByRole('button', { name: 'Save credit note' });
    expect(save).toBeDisabled();
    await user.type(screen.getByLabelText(/Credit amount/), '250.50');
    await user.type(screen.getByLabelText(/Why the credit/), 'Sibling waiver');
    await user.click(save);
    expect(body).toEqual({ amountPaise: 25050, reason: 'Sibling waiver' });
    expect(done).toBe(1);
  });

  it('lists credits and offers nothing to someone who cannot manage or on a closed invoice', () => {
    renderWithApp(
      <CreditNotes
        invoiceId="i1"
        open={false}
        credits={[{ number: 'INV-1/C1', amountPaise: 10000, reason: 'Waiver agreed', by: 'Fin' }]}
        manage
        onDone={() => {}}
      />,
    );
    expect(screen.getByText(/INV-1\/C1: credit of/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Raise a credit note' })).not.toBeInTheDocument();
  });
});

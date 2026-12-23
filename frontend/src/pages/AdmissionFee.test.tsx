import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { FeeToggle } from './AdmissionFee';

describe('FeeToggle', () => {
  it('sets a fee when there is none, then records payment', async () => {
    let fee: unknown = null;
    const calls = stubFetch((_u, init) => {
      if (init.method === 'PUT') {
        fee = {
          applicationId: 'a',
          amountPaise: 50000,
          status: 'DUE',
          method: null,
          reference: null,
          waiveReason: null,
          closedOn: null,
        };
        return { body: fee };
      }
      if (init.method === 'POST') return { body: fee };
      return fee ? { body: fee } : { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(<FeeToggle applicationId="a" childName="Asha" canManage />);
    await user.click(screen.getByRole('button', { name: 'Application fee for Asha' }));
    await user.type(await screen.findByLabelText('Fee amount (₹)'), '500');
    expect(await axeViolations(container)).toEqual([]);
    await user.click(screen.getByRole('button', { name: 'Set fee' }));
    expect(JSON.parse(String(calls.find((c) => c.init.method === 'PUT')?.init.body))).toEqual({
      amountPaise: 50000,
    });
    expect(await screen.findByText(/due$/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Record payment' }));
    expect(calls.some((c) => c.url.endsWith('/fee/paid'))).toBe(true);
  });
});

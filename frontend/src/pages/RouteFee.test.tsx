import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { RouteFee } from './RouteFee';

describe('RouteFee', () => {
  it('sets the fee and invoices the students on the route', async () => {
    const calls = stubFetch((url) =>
      url.endsWith('/invoices')
        ? { body: { invoiced: 3, alreadyInvoiced: 1, totalPaise: 720000 } }
        : { body: {} },
    );
    const user = userEvent.setup();
    renderWithApp(
      <RouteFee
        routeId="r1"
        routeName="North"
        feePaise={240000}
        canSet
        canBill
        yearId="y1"
        today="2026-12-23"
        onChanged={() => {}}
      />,
    );
    expect(screen.getByText(/per student/)).toBeInTheDocument();
    await user.clear(screen.getByLabelText('Fee in rupees for North'));
    await user.type(screen.getByLabelText('Fee in rupees for North'), '2600');
    await user.click(screen.getByRole('button', { name: 'Save fee' }));
    const put = calls.find((c) => c.init.method === 'PUT');
    expect(JSON.parse(String(put?.init.body))).toEqual({ feePaise: 260000 });
    await user.click(screen.getByRole('button', { name: 'Invoice students' }));
    const post = calls.find((c) => c.url.endsWith('/routes/r1/invoices'));
    expect(JSON.parse(String(post?.init.body))).toEqual({ academicYearId: 'y1', dueOn: '2026-12-23' });
    expect(await screen.findByText(/Invoiced 3 students/)).toBeInTheDocument();
  });
});

import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { PurchaseQuotes } from './PurchaseQuotes';

const vendors = [
  { id: 'v1', name: 'Vendor A', contact: null },
  { id: 'v2', name: 'Vendor B', contact: null },
];
const quotes = [
  {
    id: 'q2',
    vendorId: 'v2',
    vendor: 'Vendor B',
    amountPaise: 480000,
    deliveryDays: null,
    note: null,
    cheapest: true,
    chosen: false,
    chosenReason: null,
    chosenBy: null,
  },
  {
    id: 'q1',
    vendorId: 'v1',
    vendor: 'Vendor A',
    amountPaise: 520000,
    deliveryDays: 5,
    note: 'Installed',
    cheapest: false,
    chosen: false,
    chosenReason: null,
    chosenBy: null,
  },
];

describe('PurchaseQuotes', () => {
  it('compares quotes, needs a reason for the dearer one, and adds a quote', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/quotes') && init.method === 'POST') return { status: 201, body: quotes };
      if (url.endsWith('/quotes')) return { body: quotes };
      if (url.endsWith('/choose')) return { body: quotes };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const { container } = renderWithApp(
      <PurchaseQuotes
        requestId="r1"
        title="Projector"
        status="SUBMITTED"
        vendors={vendors}
        canChoose
        canAdd
      />,
    );
    await userEvent.click(screen.getByRole('button', { name: 'Quotes for Projector' }));
    expect(await screen.findByText('Cheapest')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(screen.getByRole('button', { name: 'Choose Vendor A' }));
    const confirm = screen.getByRole('button', { name: 'Confirm Vendor A' });
    expect(confirm).toBeDisabled();
    await userEvent.type(screen.getByLabelText('Why Vendor A'), 'Installation included');
    await userEvent.click(confirm);
    const choose = calls.find((c) => c.url.endsWith('/quotes/q1/choose'))!;
    expect(JSON.parse(String(choose.init.body))).toEqual({ reason: 'Installation included' });

    await userEvent.type(screen.getByLabelText('Quoted amount (rupees)'), '4500');
    await userEvent.click(screen.getByRole('button', { name: 'Add quote' }));
    const add = calls.find(
      (c) => c.init.method === 'POST' && c.url.endsWith('/purchase-requests/r1/quotes'),
    )!;
    expect(JSON.parse(String(add.init.body))).toMatchObject({ vendorId: 'v1', amountPaise: 450000 });
  });

  it('shows the purchase order of an approved request and nothing for a rejected one', async () => {
    stubFetch((url) =>
      url.endsWith('/order')
        ? {
            body: {
              number: 'PO-2026-AB12CD',
              campus: 'North Campus',
              vendor: 'Vendor A',
              vendorContact: null,
              title: 'Projector',
              description: null,
              category: 'IT Lab',
              amountPaise: 520000,
              requestedBy: 'Ravi',
              requestedOn: '2026-12-01',
              approvedBy: 'Chitra',
              status: 'APPROVED',
              deliveryDays: 5,
              quoteNote: null,
            },
          }
        : { body: [] },
    );
    const { unmount } = renderWithApp(
      <PurchaseQuotes
        requestId="r1"
        title="Projector"
        status="APPROVED"
        vendors={vendors}
        canChoose={false}
        canAdd={false}
      />,
    );
    await userEvent.click(screen.getByRole('button', { name: 'Purchase order for Projector' }));
    expect(await screen.findByText('Purchase order PO-2026-AB12CD')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Print this order' })).toBeInTheDocument();
    unmount();
    const { container } = renderWithApp(
      <PurchaseQuotes
        requestId="r2"
        title="Chairs"
        status="REJECTED"
        vendors={vendors}
        canChoose={false}
        canAdd={false}
      />,
    );
    expect(container.textContent).toBe('');
  });
});

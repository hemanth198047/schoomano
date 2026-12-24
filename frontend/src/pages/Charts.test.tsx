import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { axeViolations } from '../test/render';
import { MoneyBars, TrendChart } from './Charts';

describe('Charts', () => {
  it('describes a trend in words and passes the accessibility check', async () => {
    const { container } = render(
      <TrendChart
        title="Attendance by day"
        points={[
          { label: '1 Dec', value: 90 },
          { label: '2 Dec', value: null },
          { label: '3 Dec', value: 80 },
        ]}
      />,
    );
    expect(
      screen.getByRole('img', { name: /from 90.0% to 80.0%, lowest 80.0%, highest 90.0%/ }),
    ).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });
  it('draws nothing for a single point', () => {
    const { container } = render(<TrendChart title="x" points={[{ label: 'a', value: 50 }]} />);
    expect(container).toBeEmptyDOMElement();
  });
  it('labels bars with the amounts', () => {
    render(
      <MoneyBars
        rows={[
          { label: 'Billed', paise: 100000 },
          { label: 'Collected', paise: 50000 },
        ]}
      />,
    );
    expect(screen.getByRole('img', { name: 'Billed ₹1,000.00, Collected ₹500.00' })).toBeInTheDocument();
  });
});

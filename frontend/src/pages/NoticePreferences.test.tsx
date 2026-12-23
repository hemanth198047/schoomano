import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { NoticePreferences } from './NoticePreferences';

describe('NoticePreferences', () => {
  it('lets a parent turn text messages for announcements off', async () => {
    const calls = stubFetch((_url, init) => ({
      body: { smsAnnouncements: init.method === 'PUT' ? false : true },
    }));
    const user = userEvent.setup();
    const { container } = renderWithApp(<NoticePreferences />);
    const box = await screen.findByRole('checkbox', {
      name: /Also send school announcements as text messages/,
    });
    expect(box).toBeChecked();
    await user.click(box);
    const put = calls.find((c) => c.init.method === 'PUT');
    expect(JSON.parse(String(put?.init.body))).toEqual({ smsAnnouncements: false });
    expect(await axeViolations(container)).toEqual([]);
  });
});

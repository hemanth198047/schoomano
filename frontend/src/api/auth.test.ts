import { afterEach, describe, expect, it, vi } from 'vitest';

import { logoutSession, refreshTokens, requestOtp, verifyOtp } from './auth';

const tokens = {
  tokenType: 'Bearer',
  accessToken: 'a',
  expiresIn: 900,
  refreshToken: 'r',
  refreshExpiresIn: 86400,
};

function stub(body: unknown, ok = true) {
  const fn = vi.fn().mockResolvedValue({
    ok,
    status: ok ? 200 : 400,
    json: async () => body,
    text: async () => JSON.stringify(body),
  });
  vi.stubGlobal('fetch', fn);
  return fn;
}

afterEach(() => vi.unstubAllGlobals());

describe('sign-in calls', () => {
  it('asks for a code on the right path', async () => {
    const fn = stub({ resendAfterSeconds: 30 });
    await expect(requestOtp('http://x', '9845012345')).resolves.toEqual({ resendAfterSeconds: 30 });
    expect(String(fn.mock.calls[0]![0])).toBe('http://x/api/v1/auth/otp/request');
    expect(JSON.parse(String(fn.mock.calls[0]![1].body))).toEqual({ phone: '9845012345' });
  });

  it('verifies a code with the device label', async () => {
    const fn = stub(tokens);
    await expect(verifyOtp('http://x', '9845012345', '123456', 'Phone')).resolves.toEqual(tokens);
    expect(JSON.parse(String(fn.mock.calls[0]![1].body))).toEqual({
      phone: '9845012345',
      code: '123456',
      deviceLabel: 'Phone',
    });
  });

  it('refreshes with the refresh token', async () => {
    const fn = stub(tokens);
    await refreshTokens('http://x', 'r');
    expect(String(fn.mock.calls[0]![0])).toBe('http://x/api/v1/auth/token/refresh');
  });

  it('rejects when the server refuses', async () => {
    stub({ code: 'invalid_code', title: 'Wrong code' }, false);
    await expect(verifyOtp('http://x', '9845012345', '000000', 'Phone')).rejects.toBeDefined();
  });
});

describe('logoutSession', () => {
  it('sends the bearer token', async () => {
    const fn = stub({});
    await logoutSession('http://x', 'tok');
    expect(fn.mock.calls[0]![1].headers.Authorization).toBe('Bearer tok');
  });

  it('ignores a network failure', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('offline')));
    await expect(logoutSession('http://x', 'tok')).resolves.toBeUndefined();
  });
});

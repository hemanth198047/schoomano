import { useCallback, useEffect, useState } from 'react';
import { ScrollView, TextInput, View } from 'react-native';
import { ApiError, type Client } from '../core/api';
import {
  LEAVE_TYPES,
  cancelLeave,
  leaveLine,
  leaveProblem,
  leaveTypeName,
  loadLeave,
  requestLeave,
  type LeaveSummary,
} from '../core/leave';
import { todayIst } from '../core/compliance';
import { Body, Button, Card, Heading, Notice, colors } from '../ui';

const oops = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong.');
const box = {
  borderWidth: 1,
  borderColor: colors.line,
  borderRadius: 8,
  padding: 12,
  marginVertical: 6,
  backgroundColor: '#fff',
  color: colors.ink,
} as const;

/** A member of staff's own leave: balance, requests, a new request, and cancelling one that is still open. */
export function MyLeave({
  client,
  campusId,
  onBack,
}: {
  client: Client;
  campusId: string;
  onBack: () => void;
}) {
  const [data, setData] = useState<LeaveSummary | null | undefined>(undefined);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [type, setType] = useState<string>('CASUAL');
  const [from, setFrom] = useState(todayIst());
  const [to, setTo] = useState(todayIst());
  const [reason, setReason] = useState('');
  const [half, setHalf] = useState(false);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      setData(await loadLeave(client, campusId));
    } catch (e) {
      setError(oops(e));
      setData(null);
    }
  }, [client, campusId]);
  useEffect(() => {
    void load();
  }, [load]);

  async function send() {
    if (!data) return;
    const problem = leaveProblem(from, to, half);
    if (problem) return setError(problem);
    setBusy(true);
    setError(null);
    try {
      await requestLeave(client, data.yearId, { leaveType: type, fromDate: from, toDate: to, reason, half });
      setMessage('Leave requested.');
      setReason('');
      await load();
    } catch (e) {
      setError(oops(e));
    } finally {
      setBusy(false);
    }
  }

  async function cancel(id: string) {
    setError(null);
    try {
      await cancelLeave(client, id);
      setMessage('Leave cancelled.');
      await load();
    } catch (e) {
      setError(oops(e));
    }
  }

  return (
    <ScrollView contentContainerStyle={{ padding: 16 }}>
      <Heading>My leave</Heading>
      {error && <Notice kind="error">{error}</Notice>}
      {message && <Notice kind="info">{message}</Notice>}
      {data === undefined && <Body muted>Loading…</Body>}
      {data === null && !error && <Body>This campus has no current academic year yet.</Body>}
      {data && (
        <>
          {data.balances.map((b) => (
            <Body
              key={b.leaveType}
            >{`${leaveTypeName(b.leaveType)}: ${b.remaining} left of ${b.allowance}`}</Body>
          ))}
          <Card>
            <Heading>Ask for leave</Heading>
            <View style={{ flexDirection: 'row', flexWrap: 'wrap' }}>
              {LEAVE_TYPES.map((t) => (
                <Button
                  key={t}
                  label={`${leaveTypeName(t)}${type === t ? ' (chosen)' : ''}`}
                  quiet={type !== t}
                  onPress={() => setType(t)}
                />
              ))}
            </View>
            <TextInput accessibilityLabel="First day" value={from} onChangeText={setFrom} style={box} />
            <TextInput accessibilityLabel="Last day" value={to} onChangeText={setTo} style={box} />
            <Button label={half ? 'Half day (on)' : 'Half day (off)'} quiet onPress={() => setHalf(!half)} />
            <TextInput
              accessibilityLabel="Reason"
              placeholder="Reason (optional)"
              value={reason}
              onChangeText={setReason}
              style={box}
            />
            <Button label="Send request" busy={busy} onPress={() => void send()} />
          </Card>
          {data.requests.map((r) => (
            <Card key={r.id}>
              <Body>{leaveLine(r)}</Body>
              {r.decisionNote && <Body muted>{r.decisionNote}</Body>}
              {(r.status === 'PENDING' || r.status === 'APPROVED') && (
                <Button label={`Cancel leave from ${r.fromDate}`} quiet onPress={() => void cancel(r.id)} />
              )}
            </Card>
          ))}
        </>
      )}
      <Button label="Back" quiet onPress={onBack} />
    </ScrollView>
  );
}

import { useCallback, useEffect, useState } from 'react';
import { ScrollView, TextInput } from 'react-native';
import { ApiError, type Client } from '../core/api';
import { todayIst } from '../core/compliance';
import { announceGuest, cancelGuest, guestProblem, loadMyGuests, type ExpectedGuest } from '../core/guests';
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

/** Tell the front gate to expect a guest, and see or cancel the guests announced by this person. */
export function AnnounceGuest({
  client,
  campusId,
  onBack,
}: {
  client: Client;
  campusId: string;
  onBack: () => void;
}) {
  const [guests, setGuests] = useState<ExpectedGuest[] | null>(null);
  const [name, setName] = useState('');
  const [organisation, setOrganisation] = useState('');
  const [purpose, setPurpose] = useState('');
  const [day, setDay] = useState(todayIst());
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      setGuests(await loadMyGuests(client, campusId));
    } catch (e) {
      setError(oops(e));
      setGuests([]);
    }
  }, [client, campusId]);
  useEffect(() => {
    void load();
  }, [load]);

  async function send() {
    const problem = guestProblem(name, purpose, day);
    if (problem) return setError(problem);
    setBusy(true);
    setError(null);
    try {
      await announceGuest(client, campusId, { name, organisation, purpose, day });
      setMessage(`The gate will expect ${name.trim()} on ${day}.`);
      setName('');
      setOrganisation('');
      setPurpose('');
      await load();
    } catch (e) {
      setError(oops(e));
    } finally {
      setBusy(false);
    }
  }

  async function cancel(g: ExpectedGuest) {
    setError(null);
    try {
      await cancelGuest(client, g.id);
      setMessage(`Cancelled ${g.visitorName}.`);
      await load();
    } catch (e) {
      setError(oops(e));
    }
  }

  return (
    <ScrollView contentContainerStyle={{ padding: 16 }}>
      <Heading>Announce a guest</Heading>
      {error && <Notice kind="error">{error}</Notice>}
      {message && <Notice kind="info">{message}</Notice>}
      <Card>
        <TextInput
          accessibilityLabel="Guest name"
          placeholder="Guest name"
          value={name}
          onChangeText={setName}
          style={box}
        />
        <TextInput
          accessibilityLabel="Organisation"
          placeholder="Organisation (optional)"
          value={organisation}
          onChangeText={setOrganisation}
          style={box}
        />
        <TextInput
          accessibilityLabel="Purpose"
          placeholder="What the visit is for"
          value={purpose}
          onChangeText={setPurpose}
          style={box}
        />
        <TextInput accessibilityLabel="Day" value={day} onChangeText={setDay} style={box} />
        <Button label="Announce guest" busy={busy} onPress={() => void send()} />
      </Card>
      {guests?.map((g) => (
        <Card key={g.id}>
          <Body>{`${g.visitorName}${g.organisation ? `, ${g.organisation}` : ''}`}</Body>
          <Body muted>{`${g.expectedOn} · ${g.purpose}`}</Body>
          <Button label={`Cancel ${g.visitorName}`} quiet onPress={() => void cancel(g)} />
        </Card>
      ))}
      {guests?.length === 0 && <Body muted>No guests announced.</Body>}
      <Button label="Back" quiet onPress={onBack} />
    </ScrollView>
  );
}

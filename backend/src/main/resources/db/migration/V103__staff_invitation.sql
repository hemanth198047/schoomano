-- B138 / M01 staff invitations. The school invites a staff person (already on the staff list with an email); when that person first
-- signs in through the identity provider with the same verified email, the sign-in is linked to them and the invitation is used up.
-- An invitation lasts 14 days, can be withdrawn, and is never edited otherwise. Linking happens only through invitation_claim.
create table staff_invitation (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  person_id    uuid not null,
  email        text not null check (email = lower(email) and email ~ '^[^@[:space:]]+@[^@[:space:]]+\.[^@[:space:]]+$'),
  invited_by   uuid not null,
  invited_at   timestamptz not null default now(),
  expires_at   timestamptz not null,
  status       text not null default 'PENDING' check (status in ('PENDING','ACCEPTED','REVOKED')),
  accepted_at  timestamptz,
  revoked_by   uuid,
  revoked_at   timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, person_id) references person(tenant_id, id),
  foreign key (tenant_id, invited_by) references person(tenant_id, id),
  foreign key (tenant_id, revoked_by) references person(tenant_id, id),
  check (expires_at > invited_at),
  check ((status = 'ACCEPTED') = (accepted_at is not null)),
  check ((status = 'REVOKED') = (revoked_at is not null and revoked_by is not null))
);
create unique index staff_invitation_one_pending on staff_invitation (tenant_id, person_id) where status = 'PENDING';
create index staff_invitation_email_idx on staff_invitation (email) where status = 'PENDING';
alter table staff_invitation enable row level security;
alter table staff_invitation force row level security;
create policy tenant_isolation on staff_invitation using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, revoked_by, revoked_at) on staff_invitation to schoomano_app;

create function staff_invitation_guard() returns trigger language plpgsql as $$
declare em text;
begin
  if tg_op = 'DELETE' then raise exception 'invitations are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    select lower(provenance->>'email') into em from person where tenant_id = new.tenant_id and id = new.person_id and status = 'ACTIVE';
    if em is null or em is distinct from new.email then
      raise exception 'the email is not the one on the staff list' using errcode = 'check_violation'; end if;
    if exists (select 1 from identity i where i.tenant_id = new.tenant_id and i.person_id = new.person_id and i.deactivated_at is null) then
      raise exception 'this person can already sign in' using errcode = 'check_violation'; end if;
    if new.status <> 'PENDING' or new.expires_at <> new.invited_at + interval '14 days' then
      raise exception 'an invitation starts pending and lasts 14 days' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if old.status <> 'PENDING' or new.status = 'PENDING'
     or (new.tenant_id, new.person_id, new.email, new.invited_by, new.invited_at, new.expires_at)
        is distinct from (old.tenant_id, old.person_id, old.email, old.invited_by, old.invited_at, old.expires_at) then
    raise exception 'an invitation can only be used or withdrawn, once' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger staff_invitation_guard before insert or update or delete on staff_invitation for each row execute function staff_invitation_guard();

-- The first sign-in of an invited person. Called by the application before a school is known, with the issuer, subject and the
-- email the provider says is verified. Links the sign-in to every school that has a live invitation for that email; returns how many.
create function invitation_claim(p_issuer text, p_subject text, p_email text) returns integer
  language plpgsql volatile security definer set search_path = public as $$
declare inv record; n integer := 0;
begin
  if p_email is null or p_subject is null or p_issuer is null or p_issuer in ('dev-phone', 'phone') then return 0; end if;
  for inv in select i.id, i.tenant_id, i.person_id, i.email from staff_invitation i
               join person p on p.tenant_id = i.tenant_id and p.id = i.person_id and p.status = 'ACTIVE'
              where i.status = 'PENDING' and i.expires_at > now() and i.email = lower(p_email)
                and not exists (select 1 from identity x where x.tenant_id = i.tenant_id and x.person_id = i.person_id and x.deactivated_at is null)
                and not exists (select 1 from identity y where y.tenant_id = i.tenant_id and y.issuer = p_issuer and y.subject = p_subject)
              for update of i
  loop
    insert into identity (tenant_id, person_id, issuer, subject, email, verified_at) values (inv.tenant_id, inv.person_id, p_issuer, p_subject, inv.email, now());
    update staff_invitation set status = 'ACCEPTED', accepted_at = now() where id = inv.id;
    n := n + 1;
  end loop;
  return n;
end $$;
revoke all on function invitation_claim(text, text, text) from public;
grant execute on function invitation_claim(text, text, text) to schoomano_app;

-- B144 / M18 fixtures. A match or event against another school or team, for one activity. It is scheduled, then either played (with
-- the score) or cancelled (with a reason). A played or cancelled fixture is closed for good, and fixtures are never deleted.
create table activity_fixture (
  id            uuid primary key default gen_random_uuid(),
  tenant_id     uuid not null references tenant(id),
  activity_id   uuid not null,
  fixture_on    date not null,
  opponent      text not null check (char_length(btrim(opponent)) between 2 and 80),
  venue         text check (venue is null or char_length(btrim(venue)) between 2 and 80),
  home_away     text not null check (home_away in ('HOME','AWAY','NEUTRAL')),
  status        text not null default 'SCHEDULED' check (status in ('SCHEDULED','PLAYED','CANCELLED')),
  our_score     integer check (our_score is null or our_score between 0 and 999),
  their_score   integer check (their_score is null or their_score between 0 and 999),
  cancel_reason text check (cancel_reason is null or char_length(btrim(cancel_reason)) between 5 and 200),
  created_by    uuid not null,
  created_at    timestamptz not null default now(),
  closed_by     uuid,
  closed_at     timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, activity_id) references activity(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  check ((status = 'PLAYED') = (our_score is not null and their_score is not null)),
  check ((status = 'CANCELLED') = (cancel_reason is not null)),
  check ((status = 'SCHEDULED') = (closed_at is null))
);
create index activity_fixture_activity_idx on activity_fixture (tenant_id, activity_id, fixture_on);
alter table activity_fixture enable row level security;
alter table activity_fixture force row level security;
create policy tenant_isolation on activity_fixture using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, our_score, their_score, cancel_reason, closed_by, closed_at) on activity_fixture to schoomano_app;

create function activity_fixture_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'fixtures are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.status <> 'SCHEDULED' then raise exception 'a fixture starts scheduled' using errcode = 'check_violation'; end if;
    if exists (select 1 from activity a where a.id = new.activity_id and a.status = 'CLOSED') then
      raise exception 'this activity is closed' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if (new.tenant_id, new.activity_id, new.fixture_on, new.opponent, new.venue, new.home_away, new.created_by)
       is distinct from (old.tenant_id, old.activity_id, old.fixture_on, old.opponent, old.venue, old.home_away, old.created_by) then
    raise exception 'a fixture''s details cannot change' using errcode = 'check_violation'; end if;
  if old.status <> 'SCHEDULED' then raise exception 'a closed fixture stays closed' using errcode = 'check_violation'; end if;
  if new.status = 'PLAYED' and new.fixture_on > (now() at time zone 'Asia/Kolkata')::date then
    raise exception 'a fixture cannot be played before its day' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger activity_fixture_guard before insert or update or delete on activity_fixture
  for each row execute function activity_fixture_guard();

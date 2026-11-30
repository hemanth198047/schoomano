-- B88 external referrals on a safeguarding report (M11): who outside the school was told, when, and the reference they gave.
--  * Permanent: no edit, no delete. A closed report takes no more referrals.
--  * The date is not in the future and not before the report was raised (a day of slack for time zones).

create table safeguarding_referral (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  report_id   uuid not null,
  agency      text not null check (agency in ('POLICE','CHILD_WELFARE_COMMITTEE','CHILDLINE','HEALTH_SERVICE','SOCIAL_WORKER','OTHER')),
  referred_on date not null,
  reference   text check (reference is null or char_length(btrim(reference)) between 2 and 120),
  note        text check (note is null or char_length(note) <= 2000),
  recorded_by uuid not null,
  recorded_at timestamptz not null default clock_timestamp(),
  foreign key (tenant_id, report_id) references safeguarding_report(tenant_id, id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id)
);
create index safeguarding_referral_by_report on safeguarding_referral (tenant_id, report_id, referred_on);

create function safeguarding_referral_guard() returns trigger language plpgsql as $$
declare r record;
begin
  if tg_op <> 'INSERT' then
    raise exception 'referrals are permanent' using errcode = 'check_violation';
  end if;
  select status, reported_at into r from safeguarding_report where tenant_id = new.tenant_id and id = new.report_id;
  if r.status = 'CLOSED' then
    raise exception 'a closed report takes no more referrals' using errcode = 'check_violation';
  end if;
  if new.referred_on > current_date + 1 then
    raise exception 'the referral cannot be dated in the future' using errcode = 'check_violation';
  end if;
  if new.referred_on < r.reported_at::date - 1 then
    raise exception 'the referral cannot be dated before the report' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger safeguarding_referral_check before insert or update or delete on safeguarding_referral
  for each row execute function safeguarding_referral_guard();

alter table safeguarding_referral enable row level security;
alter table safeguarding_referral force row level security;
create policy tenant_isolation on safeguarding_referral using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on safeguarding_referral to schoomano_app;

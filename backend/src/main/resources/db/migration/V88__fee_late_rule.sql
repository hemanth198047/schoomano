-- B119: a campus's late fee. Once an invoice is more than grace_days past due and still not fully paid, the office can
-- charge one flat late fee for it, as a separate invoice under the chosen head. The rule raises nothing by itself.
-- Each overdue invoice can be charged once (the late-fee invoice's batch key is 'late:' + the overdue invoice's id).
create table fee_late_rule (
  tenant_id   uuid not null references tenant(id),
  campus_id   uuid not null,
  fee_head_id uuid not null,
  grace_days  integer not null check (grace_days between 0 and 60),
  amount_paise bigint not null check (amount_paise between 1 and 10000000),
  updated_by  uuid not null,
  updated_at  timestamptz not null default clock_timestamp(),
  primary key (tenant_id, campus_id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, fee_head_id) references fee_head(tenant_id, id),
  foreign key (tenant_id, updated_by) references person(tenant_id, id)
);

-- The head must be of this campus and in use whenever the rule is set or changed.
create function fee_late_rule_guard() returns trigger language plpgsql as $$
begin
  if not exists (select 1 from fee_head h where h.tenant_id = new.tenant_id and h.id = new.fee_head_id
                  and h.campus_id = new.campus_id and h.status = 'ACTIVE') then
    raise exception 'the late fee head must be of this campus and in use' using errcode = 'check_violation';
  end if;
  new.updated_at := clock_timestamp();
  return new;
end $$;
create trigger fee_late_rule_check before insert or update on fee_late_rule for each row execute function fee_late_rule_guard();

alter table fee_late_rule enable row level security;
alter table fee_late_rule force row level security;
create policy tenant_isolation on fee_late_rule using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (fee_head_id, grace_days, amount_paise, updated_by), delete on fee_late_rule to schoomano_app;

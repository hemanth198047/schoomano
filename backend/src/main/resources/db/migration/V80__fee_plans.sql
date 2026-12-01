-- B111: what a grade is normally charged in a year. A plan raises nothing by itself; it fills in the invoice the office issues.
create table fee_plan_line (
  id               uuid primary key default gen_random_uuid(),
  tenant_id        uuid not null references tenant(id),
  academic_year_id uuid not null,
  grade_level_id   uuid not null,
  fee_head_id      uuid not null,
  amount_paise     bigint not null check (amount_paise between 1 and 100000000),
  created_by       uuid not null,
  created_at       timestamptz not null default clock_timestamp(),
  unique (tenant_id, academic_year_id, grade_level_id, fee_head_id),
  foreign key (tenant_id, academic_year_id) references academic_year(tenant_id, id),
  foreign key (tenant_id, grade_level_id) references grade_level(tenant_id, id),
  foreign key (tenant_id, fee_head_id) references fee_head(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);

-- The head, the grade and the year must all belong to one campus, and the head must still be in use.
create function fee_plan_line_guard() returns trigger language plpgsql as $$
begin
  if not exists (
      select 1 from academic_year y
        join fee_head h on h.tenant_id = y.tenant_id and h.campus_id = y.campus_id
        join grade_level g on g.tenant_id = y.tenant_id
        join programme p on p.tenant_id = g.tenant_id and p.id = g.programme_id and p.campus_id = y.campus_id
       where y.tenant_id = new.tenant_id and y.id = new.academic_year_id and h.id = new.fee_head_id and g.id = new.grade_level_id
         and h.status = 'ACTIVE') then
    raise exception 'the fee head, grade and year must be of one campus, and the head in use' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger fee_plan_line_check before insert on fee_plan_line for each row execute function fee_plan_line_guard();

alter table fee_plan_line enable row level security;
alter table fee_plan_line force row level security;
create policy tenant_isolation on fee_plan_line using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, delete on fee_plan_line to schoomano_app;

-- B110: saved wording for notices a campus sends often. Templates are plain text only; they are not notices and reach no one.
create table notice_template (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  campus_id  uuid not null,
  title      text not null check (char_length(btrim(title)) between 3 and 120),
  body       text not null check (char_length(btrim(body)) between 1 and 2000),
  created_by uuid not null,
  created_at timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);
create unique index notice_template_title on notice_template (tenant_id, campus_id, lower(btrim(title)));
create index notice_template_by_campus on notice_template (tenant_id, campus_id, title);

alter table notice_template enable row level security;
alter table notice_template force row level security;
create policy tenant_isolation on notice_template using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, delete on notice_template to schoomano_app;

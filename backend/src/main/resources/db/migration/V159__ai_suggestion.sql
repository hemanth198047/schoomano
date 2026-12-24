-- B211 / M28: drafts the optional AI assistant produced for a person. The text the person typed is never stored, only how long it
-- was. A draft is a suggestion: the person accepts or discards it, once, and nothing is applied for them.
create table ai_suggestion (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  requested_by uuid not null,
  kind         text not null check (kind in ('NOTICE_DRAFT','COMMENT_DRAFT','SHORTEN')),
  input_chars  integer not null check (input_chars between 1 and 4000),
  output       text not null check (char_length(output) between 1 and 8000),
  status       text not null default 'SUGGESTED' check (status in ('SUGGESTED','ACCEPTED','DISCARDED')),
  created_at   timestamptz not null default now(),
  decided_at   timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, requested_by) references person(tenant_id, id),
  check ((status = 'SUGGESTED') = (decided_at is null))
);
create index ai_suggestion_by_person on ai_suggestion (tenant_id, requested_by, created_at desc);

create function ai_suggestion_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'suggestions are kept' using errcode = 'check_violation'; end if;
  if (new.id, new.tenant_id, new.requested_by, new.kind, new.input_chars, new.output, new.created_at)
     is distinct from (old.id, old.tenant_id, old.requested_by, old.kind, old.input_chars, old.output, old.created_at) or old.status <> 'SUGGESTED' then
    raise exception 'a decided suggestion is closed' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger ai_suggestion_check before update or delete on ai_suggestion for each row execute function ai_suggestion_guard();

alter table ai_suggestion enable row level security;
alter table ai_suggestion force row level security;
create policy tenant_isolation on ai_suggestion using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, decided_at) on ai_suggestion to schoomano_app;

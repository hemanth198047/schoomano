-- B158 / M09 term weighting. For a programme and year, the school gives each term a weight; the weights of one programme and
-- year never pass 100 in total, and the year's report adds up only when they make exactly 100 (the API checks that).
create table term_weight (
  tenant_id      uuid not null references tenant(id),
  term_id        uuid not null,
  weight_percent integer not null check (weight_percent between 1 and 100),
  set_by         uuid not null,
  set_at         timestamptz not null default now(),
  primary key (tenant_id, term_id),
  foreign key (tenant_id, term_id) references academic_term(tenant_id, id),
  foreign key (tenant_id, set_by) references person(tenant_id, id)
);
alter table term_weight enable row level security;
alter table term_weight force row level security;
create policy tenant_isolation on term_weight using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (weight_percent, set_by, set_at), delete on term_weight to schoomano_app;

create function term_weight_guard() returns trigger language plpgsql as $$
declare t academic_term%rowtype; total integer;
begin
  if tg_op = 'DELETE' then return old; end if;
  select * into t from academic_term where tenant_id = new.tenant_id and id = new.term_id;
  select coalesce(sum(w.weight_percent), 0) into total
    from term_weight w join academic_term x on x.tenant_id = w.tenant_id and x.id = w.term_id
   where w.tenant_id = new.tenant_id and x.programme_id = t.programme_id and x.academic_year_id = t.academic_year_id
     and w.term_id <> new.term_id;
  if total + new.weight_percent > 100 then
    raise exception 'the term weights of a programme and year cannot pass 100' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger term_weight_guard before insert or update or delete on term_weight for each row execute function term_weight_guard();

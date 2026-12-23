-- B173: quotes collected for a purchase request, compared side by side, one chosen. Choosing anything but the cheapest needs a reason.
create table purchase_quote (
  id            uuid primary key default gen_random_uuid(),
  tenant_id     uuid not null references tenant(id),
  request_id    uuid not null,
  vendor_id     uuid not null,
  amount_paise  bigint not null check (amount_paise > 0),
  delivery_days integer check (delivery_days between 0 and 365),
  note          text check (note is null or char_length(note) <= 300),
  chosen        boolean not null default false,
  chosen_reason text check (chosen_reason is null or char_length(btrim(chosen_reason)) between 5 and 300),
  chosen_by     uuid,
  chosen_at     timestamptz,
  created_by    uuid not null,
  created_at    timestamptz not null default now(),
  unique (tenant_id, id),
  unique (tenant_id, request_id, vendor_id),
  foreign key (tenant_id, request_id) references purchase_request(tenant_id, id),
  foreign key (tenant_id, vendor_id) references vendor(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  check (chosen = (chosen_by is not null and chosen_at is not null))
);
create unique index purchase_quote_one_chosen on purchase_quote (tenant_id, request_id) where chosen;

create function purchase_quote_guard() returns trigger language plpgsql as $$
declare st text; cheapest bigint;
begin
  select status into st from purchase_request where tenant_id = coalesce(new.tenant_id, old.tenant_id) and id = coalesce(new.request_id, old.request_id);
  if tg_op = 'INSERT' then
    if st <> 'SUBMITTED' then raise exception 'quotes can only be added while the request is waiting for a decision' using errcode = 'check_violation'; end if;
    if new.chosen then raise exception 'a quote is chosen after it is entered' using errcode = 'check_violation'; end if;
    if (select count(*) from purchase_quote q where q.tenant_id = new.tenant_id and q.request_id = new.request_id) >= 6 then
      raise exception 'a request can have at most 6 quotes' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if tg_op = 'DELETE' then
    if old.chosen then raise exception 'the chosen quote cannot be removed' using errcode = 'check_violation'; end if;
    if st <> 'SUBMITTED' then raise exception 'quotes cannot change once the request is decided' using errcode = 'check_violation'; end if;
    return old;
  end if;
  if (new.id, new.tenant_id, new.request_id, new.vendor_id, new.amount_paise, new.delivery_days, new.note, new.created_by, new.created_at)
     is distinct from (old.id, old.tenant_id, old.request_id, old.vendor_id, old.amount_paise, old.delivery_days, old.note, old.created_by, old.created_at) then
    raise exception 'a quote cannot be edited' using errcode = 'check_violation';
  end if;
  if old.chosen or not new.chosen then raise exception 'a quote can only be chosen, once' using errcode = 'check_violation'; end if;
  if st <> 'SUBMITTED' then raise exception 'quotes cannot change once the request is decided' using errcode = 'check_violation'; end if;
  select min(q.amount_paise) into cheapest from purchase_quote q where q.tenant_id = new.tenant_id and q.request_id = new.request_id;
  if new.amount_paise > cheapest and new.chosen_reason is null then
    raise exception 'choosing a quote that is not the cheapest needs a reason' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger purchase_quote_check before insert or update or delete on purchase_quote for each row execute function purchase_quote_guard();

alter table purchase_quote enable row level security;
alter table purchase_quote force row level security;
create policy tenant_isolation on purchase_quote using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, delete on purchase_quote to schoomano_app;
grant update (chosen, chosen_reason, chosen_by, chosen_at) on purchase_quote to schoomano_app;

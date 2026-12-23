-- B155 / M17 transport fees. A route can carry a fee for the academic year (in paise; 0 means none). The fee cannot change once
-- any student has been invoiced for the route, so every invoice for a route and year shows one amount. Invoices carry the batch key
-- 'transport-<route>-<year>'.
alter table transport_route add column fee_paise bigint not null default 0 check (fee_paise between 0 and 10000000);

create function route_fee_guard() returns trigger language plpgsql as $$
begin
  if new.fee_paise is distinct from old.fee_paise
     and exists (select 1 from invoice i where i.tenant_id = old.tenant_id and i.batch_key like 'transport-' || old.id::text || '-%') then
    raise exception 'students have been invoiced, so the route fee is fixed' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger route_fee_guard before update on transport_route for each row execute function route_fee_guard();

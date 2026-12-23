-- B150 / M18 activity fees. An activity can carry a fee (in paise; 0 means free). The fee is set while the activity is open and cannot
-- change once any member has been invoiced for it, so every invoice for an activity shows the same amount. Invoices are made from
-- the fee screen side with the batch key 'activity-<id>'.
alter table activity add column fee_paise bigint not null default 0 check (fee_paise between 0 and 10000000);

create function activity_fee_guard() returns trigger language plpgsql as $$
begin
  if new.fee_paise is distinct from old.fee_paise then
    if old.status <> 'OPEN' then
      raise exception 'a closed activity keeps its fee' using errcode = 'check_violation';
    end if;
    if exists (select 1 from invoice i where i.tenant_id = old.tenant_id and i.batch_key = 'activity-' || old.id::text) then
      raise exception 'members have been invoiced, so the fee is fixed' using errcode = 'check_violation';
    end if;
  end if;
  return new;
end $$;
create trigger activity_fee_guard before update on activity for each row execute function activity_fee_guard();

grant update (fee_paise) on activity to schoomano_app;

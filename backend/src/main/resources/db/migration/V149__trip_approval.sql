-- B201 / M26 + M12: a trip may be sent through an approval chain before families hear of it. While the linked request is
-- open, no consent is taken and the trip cannot be completed; a rejected or withdrawn request cancels the trip.

alter table trip add column workflow_request_id uuid;
alter table trip add constraint trip_workflow_fk
  foreign key (tenant_id, workflow_request_id) references workflow_request(tenant_id, id);
create unique index trip_one_per_workflow on trip (workflow_request_id) where workflow_request_id is not null;

create function trip_workflow_guard() returns trigger language plpgsql as $$
declare w workflow_request%rowtype;
begin
  if tg_op = 'INSERT' then
    if new.workflow_request_id is null then return new; end if;
    select * into w from workflow_request where tenant_id = new.tenant_id and id = new.workflow_request_id;
    if w.requester_id is distinct from new.created_by or w.campus_id <> new.campus_id or w.status <> 'PENDING' then
      raise exception 'the approval request must be an open one raised by the same person on the same campus' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if new.workflow_request_id is distinct from old.workflow_request_id then
    raise exception 'the approval chain of a trip cannot change' using errcode = 'check_violation';
  end if;
  if old.workflow_request_id is null or new.status = old.status then return new; end if;
  select * into w from workflow_request where tenant_id = new.tenant_id and id = new.workflow_request_id;
  if new.status = 'COMPLETED' and w.status <> 'APPROVED' then
    raise exception 'this trip has not been approved' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger trip_workflow before insert or update on trip
  for each row execute function trip_workflow_guard();

create function trip_consent_approved_guard() returns trigger language plpgsql as $$
begin
  if exists (select 1 from trip t join workflow_request w on w.tenant_id = t.tenant_id and w.id = t.workflow_request_id
              where t.tenant_id = new.tenant_id and t.id = new.trip_id and w.status <> 'APPROVED') then
    raise exception 'this trip has not been approved' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger trip_consent_approved before insert on trip_consent
  for each row execute function trip_consent_approved_guard();

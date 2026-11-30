-- B94 compliance owner as a linked person (M24): an item can name the member of staff who owns it, so reminders reach them.
--  * The typed owner name stays (it is part of the permanent record); the linked person is added beside it.
--  * Only staff (someone holding a current role) can be linked, never a pupil or a guardian.
--  * The link can be set or changed while the item is active; it is the only part of an item that can change besides retiring and the due date.

alter table compliance_item add column owner_person_id uuid;
alter table compliance_item add constraint compliance_item_owner_fk
  foreign key (tenant_id, owner_person_id) references person(tenant_id, id);

create function compliance_owner_guard() returns trigger language plpgsql as $$
begin
  if new.owner_person_id is not null
     and (tg_op = 'INSERT' or new.owner_person_id is distinct from old.owner_person_id) then
    if not exists (select 1 from role_grant g where g.tenant_id = new.tenant_id and g.person_id = new.owner_person_id
                    and g.valid_from <= now() and (g.valid_to is null or g.valid_to > now()))
       or exists (select 1 from student_enrollment e where e.student_person_id = new.owner_person_id) then
      raise exception 'only staff can own a compliance item' using errcode = 'check_violation';
    end if;
    if tg_op = 'UPDATE' and old.status = 'RETIRED' then
      raise exception 'a retired item stays as it is' using errcode = 'check_violation';
    end if;
  end if;
  return new;
end $$;
create trigger compliance_owner_check before insert or update on compliance_item
  for each row execute function compliance_owner_guard();

grant update (owner_person_id) on compliance_item to schoomano_app;

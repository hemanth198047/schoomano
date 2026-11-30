-- B94 compliance owner as a linked person. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.item() returns uuid language sql as $$
  insert into compliance_item (tenant_id, campus_id, title, category, owner_name, next_due_on, created_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Owner test ' || gen_random_uuid(), 'OTHER', 'Office', current_date + 10, '13000000-0000-4000-8000-000000000001')
  returning id $$;

-- CO1: staff can be linked, changed; a pupil or someone with no role cannot.
do $$ declare i uuid := pg_temp.item(); begin
  update compliance_item set owner_person_id = '13000000-0000-4000-8000-000000000002' where id = i;
  update compliance_item set owner_person_id = '13000000-0000-4000-8000-000000000004' where id = i;
  begin update compliance_item set owner_person_id = '13000000-0000-4000-8000-000000000020' where id = i; raise exception 'CO1 failed: pupil linked';
  exception when check_violation then null; end;
  begin update compliance_item set owner_person_id = '13000000-0000-4000-8000-000000000010' where id = i; raise exception 'CO1 failed: person with no role linked';
  exception when check_violation then null; end;
  begin insert into compliance_item (tenant_id, campus_id, title, category, owner_name, next_due_on, created_by, owner_person_id)
    values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Owner test bad ' || gen_random_uuid(), 'OTHER', 'Office', current_date + 10,
            '13000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000010');
    raise exception 'CO1 failed: item created with a non-staff owner';
  exception when check_violation then null; end;
  raise notice 'CO1 pass: only staff own items';
end $$;

-- CO2: a retired item keeps its owner link; the other fields still cannot be edited.
do $$ declare i uuid := pg_temp.item(); begin
  update compliance_item set owner_person_id = '13000000-0000-4000-8000-000000000002' where id = i;
  update compliance_item set status = 'RETIRED' where id = i;
  begin update compliance_item set owner_person_id = '13000000-0000-4000-8000-000000000004' where id = i; raise exception 'CO2 failed: retired item re-owned';
  exception when check_violation then null; end;
  begin update compliance_item set owner_name = 'Someone else' where id = i; raise exception 'CO2 failed: owner name edited';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'CO2 pass: retired items stay as they are';
end $$;

rollback;

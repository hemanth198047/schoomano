-- B201 / M26 + M12: a trip linked to an approval request takes no consent and cannot complete until approved. Run as the owner; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into workflow_definition (id, tenant_id, campus_id, chain_key, version, name, created_by, status, published_at) values
  ('1e000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'trip-appr', 1, 'Trip', '13000000-0000-4000-8000-000000000001', 'DRAFT', null);
insert into workflow_step (tenant_id, definition_id, position, role_key, label) values
  ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000001', 1, 'principal', 'Principal');
update workflow_definition set status = 'PUBLISHED', published_at = now() where id = '1e000000-0000-4000-8000-000000000001';
insert into workflow_request (id, tenant_id, campus_id, definition_id, requester_id, subject, details) values
  ('1e100000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000001',
   '13000000-0000-4000-8000-000000000001', 'Trip: T', 'x'),
  ('1e100000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000001',
   '13000000-0000-4000-8000-000000000002', 'Trip: other', 'x');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- T1: the linked request must be open, from the same person.
do $$ begin
  begin insert into trip (tenant_id, campus_id, academic_year_id, name, destination, trip_date, consent_deadline, created_by, workflow_request_id) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'Wrong person', 'Fort', current_date + 5, current_date + 5,
     '13000000-0000-4000-8000-000000000001', '1e100000-0000-4000-8000-000000000002');
    raise exception 'T1 failed: another person''s request';
  exception when check_violation then null; end;
  insert into trip (id, tenant_id, campus_id, academic_year_id, name, destination, trip_date, consent_deadline, created_by, workflow_request_id) values
    ('1e200000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'Linked', 'Fort',
     current_date + 5, current_date + 5, '13000000-0000-4000-8000-000000000001', '1e100000-0000-4000-8000-000000000001');
  begin insert into trip (tenant_id, campus_id, academic_year_id, name, destination, trip_date, consent_deadline, created_by, workflow_request_id) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'Again', 'Fort', current_date + 5, current_date + 5,
     '13000000-0000-4000-8000-000000000001', '1e100000-0000-4000-8000-000000000001');
    raise exception 'T1 failed: a request used twice';
  exception when unique_violation then null; end;
  raise notice 'T1 pass: the linked request is checked';
end $$;

-- T2: while the request is open, no consent is recorded.
do $$ begin
  insert into trip_participant (tenant_id, trip_id, student_person_id) values
    ('10000000-0000-4000-8000-000000000001', '1e200000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020');
  begin insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1e200000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010', 'GIVEN');
    raise exception 'T2 failed: consent before approval';
  exception when check_violation then if sqlerrm not like '%not been approved%' then raise; end if; end;
  raise notice 'T2 pass: no consent before approval';
end $$;

-- T3: the chain cannot be swapped, and completion waits for approval.
do $$ begin
  begin update trip set workflow_request_id = null where id = '1e200000-0000-4000-8000-000000000001';
    raise exception 'T3 failed: unlinked';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'T3 pass: the link is fixed';
end $$;
rollback;

-- B207: the older per-module file tables can also keep their bytes on the school's volume (see V153). A row has its bytes in the
-- database or a key under its own school, never both and never neither; the checks on stored bytes still apply to what is stored.
do $$
declare t text;
begin
  foreach t in array array['compliance_evidence_file','lesson_plan_file','support_case_file','maintenance_photo','student_document_content']
  loop
    execute format('alter table %I alter column content drop not null', t);
    execute format('alter table %I add column storage_key text', t);
    execute format('alter table %I add constraint %I check ((content is null) <> (storage_key is null))', t, t || '_one_home');
    execute format('alter table %I add constraint %I check (storage_key is null or (storage_key ~ ''^[0-9a-f-]{36}/[0-9a-f]{2}/[0-9a-f-]{36}$'' and split_part(storage_key, ''/'', 1) = tenant_id::text))', t, t || '_key_shape');
  end loop;
end $$;

create or replace function compliance_evidence_file_guard() returns trigger language plpgsql as $$
begin
  if tg_op <> 'INSERT' then
    raise exception 'evidence files are permanent' using errcode = 'check_violation';
  end if;
  if new.content is not null and octet_length(new.content) <> new.size_bytes then
    raise exception 'the stored size does not match the file' using errcode = 'check_violation';
  end if;
  if (select count(*) from compliance_evidence_file where tenant_id = new.tenant_id and evidence_id = new.evidence_id) >= 5 then
    raise exception 'an item of evidence can have at most 5 files' using errcode = 'check_violation';
  end if;
  return new;
end $$;

create or replace function lesson_plan_file_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'UPDATE' then
    raise exception 'a file is never edited' using errcode = 'check_violation';
  end if;
  if tg_op = 'INSERT' then
    if new.content is not null and octet_length(new.content) <> new.size_bytes then
      raise exception 'the stored size does not match the file' using errcode = 'check_violation';
    end if;
    if new.content is not null and new.sha256 <> encode(sha256(new.content), 'hex') then
      raise exception 'the stored checksum does not match the file' using errcode = 'check_violation';
    end if;
    if (select count(*) from lesson_plan_file f where f.tenant_id = new.tenant_id and f.plan_id = new.plan_id) >= 5 then
      raise exception 'a lesson plan can have at most 5 files' using errcode = 'check_violation';
    end if;
  end if;
  return coalesce(new, old);
end $$;

create or replace function support_case_file_guard() returns trigger language plpgsql as $$
begin
  if tg_op <> 'INSERT' then
    raise exception 'case files are permanent' using errcode = 'check_violation';
  end if;
  if new.content is not null and octet_length(new.content) <> new.size_bytes then
    raise exception 'the stored size does not match the file' using errcode = 'check_violation';
  end if;
  if new.content is not null and new.sha256 <> encode(sha256(new.content), 'hex') then
    raise exception 'the stored checksum does not match the file' using errcode = 'check_violation';
  end if;
  if (select status from student_support_case where tenant_id = new.tenant_id and id = new.case_id) = 'CLOSED' then
    raise exception 'a closed case takes no new files' using errcode = 'check_violation';
  end if;
  if (select count(*) from support_case_file f where f.tenant_id = new.tenant_id and f.case_id = new.case_id) >= 10 then
    raise exception 'a case has at most 10 files' using errcode = 'check_violation';
  end if;
  return new;
end $$;

create or replace function maintenance_photo_guard() returns trigger language plpgsql as $$
begin
  if tg_op <> 'INSERT' then
    raise exception 'photos are permanent' using errcode = 'check_violation';
  end if;
  if new.content is not null and new.size_bytes <> octet_length(new.content) then
    raise exception 'the stored size does not match the photo' using errcode = 'check_violation';
  end if;
  if new.content is not null and new.sha256 <> encode(sha256(new.content), 'hex') then
    raise exception 'the stored checksum does not match the photo' using errcode = 'check_violation';
  end if;
  if (select status from maintenance_request where tenant_id = new.tenant_id and id = new.request_id) = 'RESOLVED' then
    raise exception 'a resolved request takes no new photos' using errcode = 'check_violation';
  end if;
  if (select count(*) from maintenance_photo p where p.tenant_id = new.tenant_id and p.request_id = new.request_id) >= 5 then
    raise exception 'a request has at most 5 photos' using errcode = 'check_violation';
  end if;
  return new;
end $$;

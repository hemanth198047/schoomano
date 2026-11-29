-- B66 report cards: class average, rank and the teacher's comment (M09).
-- The published card remembers the class average, the child's rank, the class size and the comment as they were,
-- so a later change never alters it. Older cards have none of these (null). The comment is written before
-- publishing and may be edited until then; what was published stays on the card.
alter table report_card
  add column class_average numeric(5,1) check (class_average is null or class_average between 0 and 100),
  add column class_rank    integer check (class_rank is null or class_rank >= 1),
  add column class_size    integer check (class_size is null or class_size >= 1),
  add column teacher_comment text check (teacher_comment is null or char_length(teacher_comment) between 1 and 500),
  add check ((class_rank is null) = (class_size is null) and (class_rank is null or class_rank <= class_size));

create table report_card_comment (
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  term_id           uuid not null,
  comment           text not null check (char_length(btrim(comment)) between 1 and 500),
  written_by        uuid not null,
  written_at        timestamptz not null default now(),
  primary key (tenant_id, student_person_id, term_id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, term_id) references academic_term(tenant_id, id),
  foreign key (tenant_id, written_by) references person(tenant_id, id)
);
alter table report_card_comment enable row level security;
alter table report_card_comment force row level security;
create policy tenant_isolation on report_card_comment using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update, delete on report_card_comment to schoomano_app;

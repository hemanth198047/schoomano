-- B108: the gate records which kind of photo ID a visitor showed. Only the kind is kept, never the number or an image.
alter table visitor_visit add column id_checked text
  constraint visitor_id_checked_check check (id_checked is null or id_checked in
    ('AADHAAR', 'PASSPORT', 'DRIVING_LICENCE', 'VOTER_ID', 'PAN', 'EMPLOYEE_ID', 'OTHER'));

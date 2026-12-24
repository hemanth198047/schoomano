// Mirrors docs/api/openapi.yaml. Replace with generated types once the contract generator is wired (Stage B).

export type GuardianCapability =
  'VIEW_ATTENDANCE' | 'VIEW_ACADEMIC' | 'PAY_FEES' | 'GIVE_CONSENT' | 'RECEIVE_NOTICES' | 'PICKUP';

export interface Me {
  personId: string;
  displayName: string;
  tenant: { id: string; slug: string; name: string };
  roles: { roleKey: string; scopeLevel: string; scopeId: string; scopeName: string }[];
  children: {
    studentId: string;
    displayName: string;
    schoolRef: string;
    campusId?: string;
    campusName?: string;
    capabilities: GuardianCapability[];
  }[];
  policyVersion: string;
}

export interface Campus {
  id: string;
  code: string;
  name: string;
  timeZone: string;
  status: 'SETUP' | 'ACTIVE' | 'ARCHIVED';
  legalEntity: string;
  activeYear?: string;
}

export interface ResolvedConfig {
  key: string;
  value: unknown;
  version: number;
  definedAtLevel: string;
  definedAtId: string;
  inherited: boolean;
  asOf: string;
}

export interface ConfigVersion {
  id: string;
  scopeLevel: 'GROUP' | 'CAMPUS' | 'PROGRAMME';
  scopeId: string;
  version: number;
  value: unknown;
  effectiveFrom: string;
  effectiveTo?: string;
  status: 'DRAFT' | 'PUBLISHED' | 'RETIRED';
  changeNote: string;
  publishedAt?: string;
}

export interface PreviewRow {
  campusId: string;
  campusName: string;
  before: unknown;
  after: unknown;
  changed: boolean;
  programmeId?: string | null;
  programmeName?: string | null;
}

export interface AcademicYear {
  id: string;
  label: string;
  startsOn: string;
  endsOn: string;
  status: 'PLANNED' | 'ACTIVE' | 'CLOSED';
}

export interface Section {
  id: string;
  code: string;
  capacity: number | null;
  students: number;
}

export interface Grade {
  id: string;
  code: string;
  name: string;
  ordinal: number;
  sections: Section[];
}

export interface Term {
  id: string;
  label: string;
  startsOn: string;
  endsOn: string;
}

export interface Programme {
  id: string;
  code: string;
  name: string;
  board: 'CBSE' | 'CISCE' | 'IB' | 'CAMBRIDGE' | 'STATE' | 'OTHER';
  boardDetail: string | null;
  grades: Grade[];
  subjects: { id: string; code: string; name: string; status: 'ACTIVE' | 'RETIRED' }[];
  terms: Term[];
}

export interface CalendarEvent {
  id: string;
  kind: 'HOLIDAY' | 'EXAM' | 'EVENT' | 'WORKING_DAY';
  title: string;
  startsOn: string;
  endsOn: string;
  programmeId: string | null;
}

export interface FeeConcession {
  id: string;
  head: string | null;
  kind: 'PERCENT' | 'FIXED';
  percent: number | null;
  amountPaise: number | null;
  reason: string;
  by: string;
  createdAt: string;
  endedAt: string | null;
}

export interface GradePlan {
  gradeLevelId: string;
  grade: string;
  lines: { feeHeadId: string; head: string; amountPaise: number }[];
}

export interface AcademicStructure {
  campusId: string;
  campusName: string;
  years: AcademicYear[];
  year: AcademicYear | null;
  programmes: Programme[];
  calendar: CalendarEvent[];
}

export interface DateRange {
  startsOn: string;
  endsOn: string;
}

export interface RolloverPreview {
  label: string;
  dates: DateRange;
  terms: { programmeCode: string; label: string; dates: DateRange }[];
  sections: { programmeCode: string; gradeCode: string; sectionCode: string; capacity: number | null }[];
  promotions: { programmeCode: string; fromGrade: string; toGrade: string | null; students: number }[];
  warnings: string[];
}

export interface RolloverResult {
  yearId: string;
  label: string;
  startsOn: string;
  endsOn: string;
  termsCreated: number;
  sectionsCreated: number;
  studentsPlaced: number;
  studentsUnplaced: number;
  studentsCompleted: number;
}

export type ImportAction = 'CREATE' | 'UPDATE' | 'UNCHANGED' | 'CONFLICT' | 'ERROR';

export interface ImportRow {
  rowNo: number;
  externalRef: string;
  action: ImportAction;
  problems: string[];
  changes: { field: string; before: string; after: string }[];
}

export interface ImportBatch {
  id: string;
  entity: 'STUDENT';
  fileName: string;
  status: 'VALIDATED' | 'COMMITTED' | 'ROLLED_BACK' | 'DISCARDED';
  academicYearId: string;
  yearLabel: string;
  counts: Record<ImportAction | 'MISSING', number>;
  fileProblems: string[];
  missingFromFile: string[];
  createdAt: string;
  committedAt?: string;
  rolledBackAt?: string;
  purgedAt?: string;
  rowsTotal: number;
  rows: ImportRow[];
}

export interface ImportCommitResult {
  batch: ImportBatch;
  created: number;
  updated: number;
  unchanged: number;
  skipped: number;
}

export interface ImportRollbackResult {
  batch: ImportBatch;
  removed: number;
  restored: number;
  linksRestored: number;
  kept: string[];
}

export interface StudentListItem {
  id: string;
  schoolRef: string;
  displayName: string;
  programmeCode?: string;
  gradeName?: string;
  sectionCode?: string;
  sectionId?: string;
  guardians: number;
  source?: string;
  status: string;
}

export interface StudentPage {
  total: number;
  students: StudentListItem[];
}

export type Capability = GuardianCapability;

export interface GuardianView {
  relationshipId: string;
  guardianId: string;
  displayName: string;
  givenName: string;
  familyName?: string;
  mobile?: string;
  email?: string;
  relationshipType: string;
  status: 'ACTIVE' | 'RESTRICTED' | 'SUSPENDED' | 'ENDED';
  capabilities: GuardianCapability[];
  sharesHousehold: boolean;
}

export interface SiblingEntry {
  id: string;
  schoolRef: string;
  displayName: string;
  status: string;
  placement: string | null;
  sameHousehold: boolean;
  sharedGuardian: boolean;
  guardians: string[];
}

export interface Siblings {
  households: string[];
  siblings: SiblingEntry[];
}

export interface StudentProfile {
  id: string;
  schoolRef: string;
  givenName: string;
  familyName?: string;
  preferredName?: string;
  dateOfBirth?: string;
  status: string;
  view: 'STAFF' | 'GUARDIAN';
  source?: string;
  ownedFields: string[];
  placements: {
    academicYearId: string;
    yearLabel: string;
    campusName: string;
    programmeCode?: string;
    gradeName?: string;
    sectionCode?: string;
    sectionId?: string;
    status: string;
  }[];
  guardians: GuardianView[];
  households: string[];
  yourCapabilities: GuardianCapability[];
}

export interface TimetablePeriod {
  id: string;
  ordinal: number;
  label: string;
  startsAt: string;
  endsAt: string;
  kind: 'LESSON' | 'BREAK';
  /** False when the period is not held on Saturdays; missing means held. */
  onSaturday?: boolean;
}

export interface TimetableEntry {
  id: string;
  sectionId: string;
  sectionLabel: string;
  day: number;
  periodId: string;
  periodOrdinal: number;
  periodLabel: string;
  subjectId: string;
  subjectName: string;
  teacherId: string;
  teacherName: string;
  roomId: string | null;
  roomName: string | null;
}

export interface TimetableStatus {
  status: 'DRAFT' | 'PUBLISHED';
  version: number;
  publishedAt: string | null;
  clashes: {
    kind: 'TEACHER' | 'ROOM';
    day: number;
    period: string;
    resource: string;
    sections: string[];
    text: string;
  }[];
}

export interface TeacherOption {
  id: string;
  name: string;
}

export interface MyLesson {
  date: string;
  periodOrdinal: number;
  periodLabel: string;
  startsAt: string;
  endsAt: string;
  sectionLabel: string;
  subjectName: string;
  roomName: string | null;
  coverFor: string | null;
}

export interface Substitution {
  id: string;
  entryId: string;
  onDate: string;
  sectionLabel: string;
  periodOrdinal: number;
  periodLabel: string;
  subjectName: string;
  absentTeacherId: string;
  absentTeacherName: string;
  substituteId: string;
  substituteName: string;
  reason: string;
}

export type AttendanceStatus = 'PRESENT' | 'ABSENT' | 'LATE' | 'LEAVE';

export interface AttendanceRosterRow {
  studentId: string;
  schoolRef: string;
  name: string;
  status: AttendanceStatus | null;
  version: number | null;
}

export interface AttendanceRoster {
  sectionId: string;
  sectionLabel: string;
  date: string;
  students: AttendanceRosterRow[];
  openConflicts: number;
}

export interface AttendanceMarkResult {
  studentId: string;
  outcome: 'CREATED' | 'UPDATED' | 'UNCHANGED' | 'CONFLICT' | 'REJECTED';
  status: AttendanceStatus | null;
  version: number | null;
  message: string | null;
}

export interface AttendanceBatchResult {
  results: AttendanceMarkResult[];
  conflicts: number;
  replayed: boolean;
}

export interface AttendanceConflict {
  id: string;
  studentId: string;
  studentName: string;
  sectionLabel: string;
  date: string;
  currentStatus: AttendanceStatus;
  currentVersion: number;
  attemptedStatus: AttendanceStatus;
  attemptedBy: string;
  attemptedMarkedAt: string;
}

export interface InboxItem {
  id: string;
  kind:
    | 'ANNOUNCEMENT'
    | 'ATTENDANCE'
    | 'SUBSTITUTION'
    | 'APPROVAL'
    | 'VISITOR'
    | 'SECURITY'
    | 'OPERATIONS'
    | 'SUPPORT'
    | 'ACTIVITY';
  title: string;
  body: string;
  receivedAt: string;
  read: boolean;
  noticeId?: string;
  fileCount?: number;
}

export interface NoticeTemplate {
  id: string;
  title: string;
  body: string;
  by: string;
}

export interface SentNotice {
  id: string;
  title: string;
  audience: string;
  createdAt: string;
  people: number;
  read: number;
  smsSent: number;
  smsWaiting: number;
  smsFailed: number;
  smsSkipped: number;
}

export interface InvoiceSummary {
  id: string;
  number: string;
  status: 'ISSUED' | 'PARTIALLY_PAID' | 'PAID' | 'CANCELLED';
  studentId: string;
  studentName: string;
  dueOn: string;
  totalPaise: number;
  paidPaise: number;
  overdue: boolean;
}

export interface InvoicePayment {
  id: string;
  amountPaise: number;
  method: 'GATEWAY' | 'CASH' | 'CHEQUE' | 'UPI_OFFICE';
  status: 'PENDING' | 'SUCCEEDED' | 'FAILED' | 'NEEDS_REFUND' | 'EXPIRED';
  reference: string | null;
  createdAt: string;
  completedAt: string | null;
  refundedPaise: number;
}

export interface InvoiceRefund {
  id: string;
  paymentId: string;
  amountPaise: number;
  method: string;
  reference: string | null;
  reason: string;
  by: string;
  at: string;
}

export interface InvoiceDetail {
  invoice: InvoiceSummary;
  lines: { description: string; amountPaise: number }[];
  payments: InvoicePayment[];
  refunds: InvoiceRefund[];
  credits?: { number: string; amountPaise: number; reason: string; by: string; createdAt: string }[];
}

export interface PaymentOrder {
  paymentId: string;
  orderId: string;
  amountPaise: number;
  provider: string;
  sandbox: boolean;
}

export interface Reconciliation {
  days: { date: string; method: string; payments: number; totalPaise: number }[];
  exceptions: { kind: string; invoiceNumber: string; amountPaise: number; at: string; detail: string }[];
  collectedPaise: number;
}

export interface SupportGrant {
  id: string;
  supportUserRef: string;
  purpose: string;
  approvedBy: string;
  startsAt: string;
  expiresAt: string;
  revokedAt: string | null;
  state: 'ACTIVE' | 'UPCOMING' | 'EXPIRED' | 'REVOKED';
}

export interface AuditRow {
  seq: number;
  occurredAt: string;
  actorKind: string;
  actorName: string;
  action: string;
  resourceType: string;
  resourceId: string | null;
  outcome: string;
  reason: string | null;
  correlationId: string | null;
}

export interface BreakGlassGrant {
  id: string;
  person: string;
  personId: string;
  resourceType: 'health_record' | 'safeguarding_case';
  resourceId: string;
  justification: string;
  grantedAt: string;
  expiresAt: string;
  state: 'ACTIVE' | 'EXPIRED' | 'ENDED';
  opened: number;
  reviewedBy: string | null;
  reviewedAt: string | null;
  outcome: 'APPROPRIATE' | 'INAPPROPRIATE' | 'ESCALATED' | null;
  note: string | null;
}

export interface OperationsHealth {
  at: string;
  supportAccessLive: number;
  checks: { key: string; label: string; level: 'OK' | 'ATTENTION'; detail: string }[];
}

export interface OperationsEvent {
  key: string;
  label: string;
  level: 'OK' | 'ATTENTION';
  at: string;
}

export interface AuditVerification {
  checked: number;
  intact: boolean;
  brokenSeq: number | null;
  problem: string | null;
}

export type MarkKind = 'SCORED' | 'ABSENT' | 'EXEMPT';

export interface AssessmentItem {
  id: string;
  sectionId: string;
  subjectId: string;
  subjectName: string;
  termId: string;
  termLabel: string;
  name: string;
  maxMarks: number;
  weightPercent: number;
  heldOn: string | null;
  status: 'OPEN' | 'LOCKED';
  marksEntered: number;
  students: number;
}

export interface MarkRow {
  studentId: string;
  schoolRef: string;
  name: string;
  kind: MarkKind | null;
  marks: number | null;
  version: number | null;
}

export interface AssessmentMarks {
  assessment: AssessmentItem;
  marks: MarkRow[];
}

export interface MarksResult {
  created: number;
  changed: number;
  unchanged: number;
}

export interface SubjectLine {
  subjectId: string;
  name: string;
  percent: number;
  grade: string;
  assessments: number;
}

export interface StudentPreview {
  studentId: string;
  name: string;
  subjects: SubjectLine[];
  overallPercent: number;
  overallGrade: string;
  publishedRevision: number | null;
  changed: boolean;
  rank?: number;
  classSize?: number;
  classAverage?: number;
  comment?: string | null;
  coScholastic?: Record<string, string>;
}

export interface ReportPreview {
  sectionId: string;
  termId: string;
  ready: boolean;
  blockers: string[];
  gradeScaleVersion: number | null;
  students: StudentPreview[];
}

export interface PublishResult {
  published: number;
  unchanged: number;
}

export type AdmissionStatus =
  'ENQUIRY' | 'APPLIED' | 'OFFERED' | 'ACCEPTED' | 'ENROLLED' | 'DECLINED' | 'WITHDRAWN' | 'REJECTED';

export interface AdmissionItem {
  id: string;
  yearId: string;
  gradeLevelId: string;
  gradeName: string;
  programmeCode: string;
  childName: string;
  dateOfBirth: string | null;
  guardianName: string;
  guardianMobile: string;
  guardianEmail: string | null;
  source: string;
  notes: string | null;
  status: AdmissionStatus;
  studentId: string | null;
  createdAt: string;
  priority?: 'NORMAL' | 'SIBLING' | 'STAFF_WARD';
  priorityNote?: string | null;
  waitlistedAt?: string | null;
}

export interface AdmissionSeats {
  gradeLevelId: string;
  gradeName: string;
  programmeCode: string;
  capacity: number | null;
  enrolled: number;
  held: number;
}

export interface AdmissionListing {
  items: AdmissionItem[];
  seats: AdmissionSeats[];
}

export interface HomeworkItem {
  id: string;
  sectionId: string;
  subjectId: string;
  subjectName: string;
  title: string;
  instructions: string | null;
  assignedOn: string;
  dueOn: string;
  status: 'ACTIVE' | 'CANCELLED';
}

export interface HomeworkSubmission {
  studentId: string;
  studentName: string;
  status: 'SUBMITTED' | 'LATE' | 'EXCUSED' | 'MISSING' | null;
  feedback: string | null;
  markedAt: string | null;
  acknowledgedAt: string | null;
}

export interface LessonPlan {
  id: string;
  unitId: string;
  title: string;
  objectives: string;
  activities: string | null;
  resources: string | null;
  periods: number;
  authorId: string;
  author: string;
  updatedAt: string;
  files: LessonPlanFile[];
}

export interface LessonPlanFile {
  id: string;
  fileName: string;
  contentType: string;
  sizeBytes: number;
  by: string;
  at: string;
}

export interface LessonLogEntry {
  id: string;
  taughtOn: string;
  subjectId: string;
  subjectName: string;
  periodId: string | null;
  periodLabel: string | null;
  lessonPlanId: string | null;
  planTitle: string | null;
  summary: string;
  recordedBy: string;
  updatedAt: string;
}

export interface LessonSlot {
  periodId: string;
  periodLabel: string;
  startsAt: string;
  subjectId: string;
  subjectName: string;
  teacher: string;
  logged: LessonLogEntry | null;
}

export interface SchemeUnit {
  id: string;
  ordinal: number;
  title: string;
  plannedPeriods: number | null;
  planPeriods: number;
  boardRef: string | null;
}

export interface Scheme {
  terms: {
    termId: string;
    label: string;
    startsOn: string;
    endsOn: string;
    units: SchemeUnit[];
    plannedPeriods: number;
  }[];
  unscheduled: SchemeUnit[];
}

export interface CoverageUnit {
  id: string;
  ordinal: number;
  title: string;
  outcomes: string | null;
  coveredOn: string | null;
}

export interface Coverage {
  subjectId: string;
  total: number;
  covered: number;
  units: CoverageUnit[];
}

export type SupportStatus = 'OPEN' | 'MONITORING' | 'CLOSED';

export interface SupportConcern {
  id: string;
  studentId: string;
  studentName: string;
  category: string;
  description: string;
  raisedBy: string;
  raisedAt: string;
  status: 'OPEN' | 'TAKEN' | 'DECLINED';
  caseId: string | null;
  handledNote: string | null;
}

export interface SupportCaseSummary {
  id: string;
  studentId: string;
  studentName: string;
  category: string;
  title: string;
  status: SupportStatus;
  reviewOn: string | null;
  reviewDue: boolean;
  openedOn: string;
}

export interface SupportCaseDetail {
  summary: SupportCaseSummary;
  closedReason: string | null;
  notes: { id: string; body: string; author: string; at: string }[];
  goals: SupportGoal[];
  referrals: SupportReferral[];
  files: SupportCaseFile[];
}

export interface SupportCaseFile {
  id: string;
  fileName: string;
  contentType: string;
  sizeBytes: number;
  by: string;
  at: string;
}

export interface SupportReferral {
  id: string;
  kind: 'COUNSELLOR' | 'EXTERNAL';
  counsellorId: string | null;
  target: string;
  reason: string;
  status: ReferralStatus;
  outcomeNote: string | null;
  by: string;
  at: string;
  concludedAt: string | null;
  acceptedAt: string | null;
}

export type ReferralStatus = 'OPEN' | 'ACCEPTED' | 'COMPLETED' | 'WITHDRAWN' | 'DECLINED';

export interface SupportCounsellor {
  id: string;
  name: string;
}

export interface SupportReferralQueueItem {
  id: string;
  caseId: string;
  studentId: string;
  studentName: string;
  caseTitle: string;
  kind: 'COUNSELLOR' | 'EXTERNAL';
  target: string;
  reason: string;
  status: ReferralStatus;
  at: string;
}

export interface SupportGoal {
  id: string;
  goal: string;
  targetOn: string | null;
  status: 'OPEN' | 'MET' | 'DROPPED';
  outcomeNote: string | null;
  overdue: boolean;
  by: string;
  at: string;
}

export type SafeguardingStatus = 'REPORTED' | 'TRIAGED' | 'UNDER_REVIEW' | 'ESCALATED' | 'CLOSED';

export interface SafeguardingReceipt {
  id: string;
  receivedAt: string;
  message: string;
}

export interface SafeguardingSummary {
  id: string;
  studentId: string;
  studentName: string;
  category: string;
  severity: 'LOW' | 'MEDIUM' | 'HIGH' | 'IMMEDIATE';
  status: SafeguardingStatus;
  reportedAt: string;
  triageDueAt: string;
  triageOverdue: boolean;
}

export interface SafeguardingDetail {
  summary: SafeguardingSummary;
  description: string;
  occurredOn: string | null;
  reportedBy: string;
  actions: { from: string; to: string | null; note: string | null; by: string; at: string }[];
  referrals: SafeguardingReferral[];
  team: { personId: string; name: string; addedBy: string; addedAt: string }[];
  guardianDecisions?: GuardianDecision[];
}

export interface GuardianDecision {
  decision: 'INFORMED' | 'WITHHELD';
  reason: string | null;
  reviewOn: string | null;
  by: string;
  at: string;
  reviewOverdue: boolean;
}

export interface SafeguardingReferral {
  id: string;
  agency: string;
  referredOn: string;
  reference: string | null;
  note: string | null;
  by: string;
  at: string;
}

export interface HealthVisit {
  id: string;
  visitedAt: string;
  complaint: string;
  actionTaken: string | null;
  outcome: 'RETURNED_TO_CLASS' | 'SENT_HOME' | 'REFERRED' | 'OTHER';
  guardianInformed: boolean;
  recordedBy: string;
  guardiansNotified?: number;
}

export interface HealthRecord {
  studentId: string;
  studentName: string;
  bloodGroup: string | null;
  allergies: string | null;
  conditions: string | null;
  medicines: string | null;
  emergencyFlag: string | null;
  updatedAt: string | null;
  updatedBy: string | null;
  visits: HealthVisit[];
}

export interface HealthFlag {
  studentId: string;
  studentName: string;
  flag: string | null;
}

export interface Budget {
  id: string;
  category: string;
  amountPaise: number;
  committedPaise: number;
  paidPaise: number;
}

export interface Vendor {
  id: string;
  name: string;
  contact: string | null;
}

export type PurchaseStatus = 'SUBMITTED' | 'APPROVED' | 'REJECTED' | 'CANCELLED' | 'PAID';

export interface PurchaseRequest {
  id: string;
  budgetId: string;
  category: string;
  vendor: string | null;
  title: string;
  description: string | null;
  amountPaise: number;
  status: PurchaseStatus;
  requestedBy: string;
  requestedAt: string;
  needsPrincipal: boolean;
  paidPaise: number | null;
  paymentReference: string | null;
  workflowRequestId: string | null;
  waitingFor: string | null;
  history: { from: string | null; to: string; note: string | null; by: string; at: string }[];
  /** Value of goods received so far, in paise. */
  receivedPaise?: number;
}

export interface StaffMember {
  personId: string;
  name: string;
  employeeNo: string;
  designation: string;
  department: string | null;
  employmentType: 'FULL_TIME' | 'PART_TIME' | 'CONTRACT';
  joinedOn: string;
  status: 'ACTIVE' | 'LEFT';
  leftOn: string | null;
}

export interface PersonMatch {
  personId: string;
  name: string;
  schoolRef: string | null;
  hasProfile: boolean;
}

export interface LeaveBalance {
  leaveType: 'CASUAL' | 'SICK' | 'EARNED';
  allowance: number;
  approved: number;
  pending: number;
  remaining: number;
  carried: number;
}

export type LeaveStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED';

export interface LeaveRequest {
  id: string;
  personId: string;
  name: string;
  leaveType: string;
  fromDate: string;
  toDate: string;
  days: number;
  reason: string | null;
  status: LeaveStatus;
  decidedBy: string | null;
  decisionNote: string | null;
  requestedAt: string;
  workflowRequestId: string | null;
  waitingFor: string | null;
  /** FIRST or SECOND half of the day for a half-day request; absent or null for whole days. */
  halfDay?: 'FIRST' | 'SECOND' | null;
}

export interface TransportStop {
  id: string;
  sequence: number;
  name: string;
  pickupTime: string;
}

export interface TransportRoute {
  id: string;
  name: string;
  vehicleId: string | null;
  vehicle: string | null;
  capacity: number | null;
  driverName: string;
  driverPhone: string | null;
  assigned: number;
  feePaise?: number;
  stops: TransportStop[];
}

export interface RetiredTransport {
  vehicles: Vehicle[];
  routes: { id: string; name: string; vehicle: string | null; driverName: string }[];
}

export interface Vehicle {
  id: string;
  registration: string;
  capacity: number;
}

export interface TransportDocument {
  id: string;
  subjectType: 'VEHICLE' | 'DRIVER';
  subjectId: string;
  subject: string;
  kind: string;
  reference: string;
  issuedOn: string | null;
  validUntil: string;
  state: 'EXPIRED' | 'EXPIRING' | 'VALID';
  daysLeft: number;
}

export interface BoardingRecord {
  studentId: string;
  trip: 'MORNING' | 'AFTERNOON';
  event: 'BOARDED' | 'ALIGHTED';
  tripDate: string;
  recordedAt: string;
  replayed: boolean;
}

export interface RosterEntry {
  assignmentId: string;
  studentId: string;
  name: string;
  stop: string;
  pickupTime: string;
  today: BoardingRecord[];
  emergencyFlag?: string | null;
}

export interface Activity {
  id: string;
  name: string;
  kind: 'CLUB' | 'SPORT' | 'ARTS' | 'OTHER';
  capacity: number | null;
  leadName: string | null;
  status: 'OPEN' | 'CLOSED';
  members: number;
  sessions: number;
  /** Fee per member in paise; 0 means free. */
  feePaise?: number;
  /** Guardians must say yes before a child can join. */
  requiresConsent?: boolean;
}

export interface ActivityAchievement {
  id: string;
  activityId: string;
  activityName: string;
  studentId: string;
  studentName: string;
  title: string;
  level: 'SCHOOL' | 'DISTRICT' | 'STATE' | 'NATIONAL' | 'INTERNATIONAL';
  achievedOn: string;
  note: string | null;
  voided: boolean;
  voidReason: string | null;
}

export interface ActivityMember {
  id: string;
  studentId: string;
  name: string;
  joinedOn: string;
}

export interface WaitlistEntry {
  id: string;
  studentId: string;
  name: string;
  position: number;
  addedAt: string;
}

export interface ActivitySession {
  id: string;
  sessionDate: string;
  topic: string | null;
  present: number;
  absent: number;
}

export interface Trip {
  id: string;
  name: string;
  destination: string;
  tripDate: string;
  costPaise: number;
  consentDeadline: string;
  capacity: number | null;
  status: 'PLANNED' | 'COMPLETED' | 'CANCELLED';
  invited: number;
  given: number;
  declined: number;
  departed: number;
  returned: number;
  approval?: 'PENDING' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN' | null;
}

export interface TripParticipant {
  id: string;
  studentId: string;
  name: string;
  consent: 'NONE' | 'GIVEN' | 'DECLINED';
  departed: boolean;
  returned: boolean;
}

export interface TripReadiness {
  plan: { riskAssessment: string; maxStudentsPerStaff: number; emergencyLine: string } | null;
  staff: { staffId: string; name: string; role: 'LEAD' | 'ATTENDANT' }[];
  consenting: number;
  awaitingAnswer: number;
  staffNeeded: number;
  ready: boolean;
  problems: string[];
}

export interface TripDaySheet {
  tripName: string;
  destination: string;
  tripDate: string;
  emergencyLine: string | null;
  staff: { staffId: string; name: string; role: string }[];
  children: {
    studentId: string;
    name: string;
    departed: boolean;
    returned: boolean;
    guardians: { name: string; mobile: string | null }[];
    medicalDeclaration?: string | null;
    emergencyPhone?: string | null;
    emergencyFlag?: string | null;
  }[];
}

export interface GatePass {
  id: string;
  studentId: string;
  student: string;
  validOn: string;
  reason: string;
  collectorName: string;
  collectorRelation: string;
  collectorPhone: string | null;
  status: 'ISSUED' | 'RELEASED' | 'CANCELLED';
  issuedBy: string;
  releasedAt: string | null;
  releasedBy: string | null;
}

export interface FacilityRoom {
  id: string;
  code: string;
  name: string;
  capacity: number | null;
  status: string;
}

export interface RoomBooking {
  id: string;
  roomId: string;
  roomName: string;
  purpose: string;
  startsAt: string;
  endsAt: string;
  bookedBy: string;
  mine: boolean;
  status: 'BOOKED' | 'PENDING' | 'REJECTED' | 'CANCELLED';
  seriesId: string | null;
  decisionNote: string | null;
}

export interface MaintenanceIssue {
  id: string;
  roomId: string | null;
  roomName: string | null;
  title: string;
  description: string | null;
  priority: 'LOW' | 'NORMAL' | 'URGENT';
  status: 'OPEN' | 'IN_PROGRESS' | 'RESOLVED';
  reportedBy: string;
  reportedAt: string;
  resolution: string | null;
  resolvedAt: string | null;
  assignedToId: string | null;
  assignedTo: string | null;
  reportedById: string;
  photos: { id: string; fileName: string }[];
}

export interface MaintenanceAssignee {
  personId: string;
  name: string;
  designation: string;
}

export interface ComplianceCampusStanding {
  campusId: string;
  campusName: string;
  overdue: number;
  dueSoon: number;
  current: number;
  done: number;
  retired: number;
}

export interface ComplianceItem {
  id: string;
  title: string;
  category: 'FIRE_SAFETY' | 'HEALTH_SAFETY' | 'PRIVACY' | 'SAFEGUARDING' | 'FINANCE' | 'STATUTORY' | 'OTHER';
  ownerName: string;
  repeatMonths: number | null;
  nextDueOn: string | null;
  status: 'ACTIVE' | 'RETIRED';
  standing: 'OVERDUE' | 'DUE_SOON' | 'CURRENT' | 'DONE' | 'RETIRED';
  lastDoneOn: string | null;
  lastReference: string | null;
  evidenceCount: number;
  ownerPersonId: string | null;
  ownerLinkedName: string | null;
}

export interface ComplianceEvidence {
  id: string;
  doneOn: string;
  reference: string | null;
  note: string | null;
  validUntil: string | null;
  recordedBy: string;
  recordedAt: string;
  files: ComplianceEvidenceFile[];
}

export interface ComplianceEvidenceFile {
  id: string;
  fileName: string;
  contentType: string;
  sizeBytes: number;
}

export interface AnalyticsOverview {
  yearId: string;
  yearLabel: string;
  enrolment: { enrolled: number; withdrawn: number; transferredOut: number; completed: number };
  attendance: {
    from: string;
    to: string;
    sessions: number;
    marks: number;
    attended: number;
    absent: number;
    percent: number | null;
    days: { date: string; marks: number; attended: number; percent: number | null }[];
    sections: { section: string; marks: number; attended: number; percent: number | null }[];
  };
  fees: {
    invoices: number;
    billedPaise: number;
    collectedPaise: number;
    outstandingPaise: number;
    collectedPercent: number | null;
    overdueInvoices: number;
    overduePaise: number;
  };
}

export interface WorkflowDecisionLine {
  roleKey: string;
  decision: 'APPROVED' | 'REJECTED';
  decidedBy: string;
  note: string | null;
  decidedAt: string;
}

export interface WorkflowStep {
  position: number;
  roleKey: string;
  label: string;
  decision: 'APPROVED' | 'REJECTED' | null;
  decidedBy: string | null;
  note: string | null;
  decidedAt: string | null;
  mode?: 'SINGLE' | 'ANY_OF' | 'ALL_OF';
  alsoRoleKeys?: string[];
  decisions?: WorkflowDecisionLine[];
}

export interface WorkflowChain {
  id: string;
  chainKey: string;
  version: number;
  name: string;
  status: 'DRAFT' | 'PUBLISHED' | 'RETIRED';
  steps: WorkflowStep[];
  escalateTo?: string | null;
}

export interface WorkflowRequest {
  id: string;
  chainName: string;
  chainVersion: number;
  subject: string;
  details: string | null;
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN';
  currentStep: number;
  waitingFor: string | null;
  requester: string;
  mine: boolean;
  submittedAt: string;
  closedAt: string | null;
  steps: WorkflowStep[];
}

export interface Visit {
  id: string;
  visitorName: string;
  organisation: string | null;
  phone: string | null;
  purpose: string;
  host: string | null;
  badgeNo: string | null;
  checkedInAt: string;
  checkedInBy: string;
  checkedOutAt: string | null;
  inside: boolean;
  idChecked: IdKind | null;
}

export type IdKind =
  'AADHAAR' | 'PASSPORT' | 'DRIVING_LICENCE' | 'VOTER_ID' | 'PAN' | 'EMPLOYEE_ID' | 'OTHER';

export interface VisitHost {
  personId: string;
  name: string;
  designation: string;
}

export interface ExpectedVisit {
  id: string;
  visitorName: string;
  organisation: string | null;
  purpose: string;
  expectedOn: string;
  host: string;
  status: 'EXPECTED' | 'ARRIVED' | 'CANCELLED';
}

export interface ApiKey {
  id: string;
  name: string;
  hint: string;
  createdAt: string;
  expiresAt: string;
  lastUsedAt: string | null;
  revokedAt: string | null;
  status: 'ACTIVE' | 'EXPIRED' | 'REVOKED';
  createdBy: string | null;
  hourlyLimit?: number;
  /** Groups of routes the key is held to; empty means no limit beyond its role. */
  scopes?: string[];
}

export interface ApiKeyUsage {
  hourlyLimit: number;
  requestsThisHour: number;
  hours: { hour: string; requests: number; blocked: number }[];
}

export interface ApiKeyIssued {
  key: ApiKey;
  secret: string;
}

export interface Webhook {
  id: string;
  name: string;
  url: string;
  eventTypes: string[];
  active: boolean;
  failures: number;
  createdAt: string;
  disabledAt: string | null;
  disabledReason: string | null;
  secretRotatedAt?: string | null;
  oldSecretValidUntil?: string | null;
  /** Set when the endpoint hears only about one campus. */
  campusId?: string | null;
}

export interface WebhookIssued {
  endpoint: Webhook;
  secret: string;
}

export interface WebhookDelivery {
  id: string;
  eventType: string;
  status: 'PENDING' | 'SENT' | 'FAILED';
  attempts: number;
  lastStatus: number | null;
  lastError: string | null;
  createdAt: string;
  sentAt: string | null;
  replayCount?: number;
}

export interface ScheduledNotice {
  id: string;
  title: string;
  audience: string;
  sendAt: string;
  status: 'SCHEDULED' | 'FAILED';
  by: string;
  mine: boolean;
  error: string | null;
}

export interface RoomEquipmentLine {
  id: string;
  roomId: string;
  item: string;
  quantity: number;
}

export interface MaintenancePlan {
  id: string;
  title: string;
  description: string | null;
  roomId: string | null;
  roomName: string | null;
  priority: 'LOW' | 'NORMAL' | 'URGENT';
  everyDays: number;
  nextDue: string;
  active: boolean;
  by: string;
}

export interface LateFeeRule {
  feeHeadId: string;
  head: string;
  graceDays: number;
  amountPaise: number;
}

export interface OverdueInvoice {
  invoiceId: string;
  number: string;
  studentName: string;
  dueOn: string;
  outstandingPaise: number;
}

export interface HouseView {
  id: string;
  name: string;
  colour: string | null;
  status: 'ACTIVE' | 'RETIRED';
  members: number;
}

export interface HouseLeader {
  houseId: string;
  house: string;
  role: 'CAPTAIN' | 'VICE_CAPTAIN';
  studentId: string;
  student: string;
  appointedOn: string;
}

export interface HouseStanding {
  houseId: string;
  name: string;
  colour: string | null;
  points: number;
  rank: number;
}

export interface HousePoint {
  id: string;
  houseId: string;
  house: string;
  studentId: string | null;
  student: string | null;
  points: number;
  reason: string;
  awardedBy: string;
  awardedAt: string;
}

export interface TransportIncident {
  id: string;
  routeId: string;
  route: string;
  kind: 'DELAY' | 'BREAKDOWN' | 'ACCIDENT' | 'BEHAVIOUR' | 'OTHER';
  severity: 'MINOR' | 'MAJOR';
  description: string;
  occurredAt: string;
  reportedBy: string;
  status: 'OPEN' | 'RESOLVED';
  resolution: string | null;
  resolvedBy: string | null;
  resolvedAt: string | null;
  notifiedAt: string | null;
  notifiedCount: number | null;
}

export interface AuthorisedCollector {
  id: string;
  studentId: string;
  name: string;
  relation: string;
  phone: string | null;
  addedBy: string;
}

export interface AdmissionFollowUp {
  id: string;
  applicationId: string;
  childName: string;
  guardianName: string;
  guardianMobile: string;
  applicationStatus: string;
  dueOn: string;
  action: string;
  status: 'OPEN' | 'DONE' | 'CANCELLED';
  outcome: string | null;
  overdue: boolean;
}

export interface ActivityReportRow {
  id: string;
  name: string;
  kind: 'CLUB' | 'SPORT' | 'ARTS' | 'OTHER';
  status: 'OPEN' | 'CLOSED';
  members: number;
  waiting: number;
  sessions: number;
  attendancePercent: number | null;
  achievements: number;
  lowAttendance: number;
}

export interface ActivityParticipation {
  studentId: string;
  name: string;
  joinedOn: string;
  sessions: number;
  attended: number;
  percent: number | null;
}

export interface TermWeight {
  termId: string;
  label: string;
  weightPercent: number;
}

export interface AnnualSummary {
  sectionId: string;
  ready: boolean;
  blockers: string[];
  students: {
    studentId: string;
    name: string;
    overallPercent: number;
    grade: string;
    rank: number | null;
    terms: { termId: string; label: string; weightPercent: number; percent: number }[];
  }[];
}

export interface StaffContract {
  id: string;
  kind: 'PERMANENT' | 'FIXED_TERM' | 'PROBATION' | 'CONSULTANT';
  startsOn: string;
  endsOn: string | null;
  notes: string | null;
  status: 'RUNNING' | 'ENDED';
  closedOn: string | null;
}

export interface StaffExit {
  id: string;
  personId: string;
  lastDay: string;
  reason: string;
  status: 'OPEN' | 'COMPLETED' | 'WITHDRAWN';
  done: { item: string; doneBy: string; doneAt: string; note: string | null }[];
  remaining: string[];
}

export interface FunnelRow {
  key: string;
  label: string;
  enquiries: number;
  applied: number;
  offered: number;
  enrolled: number;
  lost: number;
  conversionPercent: number | null;
}

export interface AdmissionFunnel {
  bySource: FunnelRow[];
  byGrade: FunnelRow[];
  total: FunnelRow;
}

export interface AdmissionStep {
  id: string;
  applicationId: string;
  kind: 'ENTRANCE_TEST' | 'INTERVIEW';
  scheduledOn: string;
  status: 'SCHEDULED' | 'DONE' | 'CANCELLED';
  result: 'PASS' | 'FAIL' | 'HOLD' | null;
  score: number | null;
  note: string | null;
}

export interface AttachedFile {
  id: string;
  fileName: string;
  contentType: string;
  sizeBytes: number;
  by: string;
  at: string;
}

export interface SchoolFigures {
  yearId: string;
  from: string;
  to: string;
  homework: {
    set: number;
    cancelled: number;
    expected: number;
    handedIn: number;
    handedInPercent: number | null;
    classes: { section: string; expected: number; handedIn: number; percent: number | null }[];
    hiddenSmallClasses: number;
  };
  admissions: {
    enquiries: number;
    applied: number;
    offered: number;
    enrolled: number;
    enrolledPercent: number | null;
  };
  staff: {
    activeStaff: number;
    leftStaff: number;
    leaveRequests: number;
    leaveDays: number;
    byType: { type: string; requests: number; days: number }[];
    attendanceMarks: number;
    attendancePresent: number;
    attendancePercent: number | null;
  };
}

export interface SupportShare {
  id: string;
  caseId: string;
  summary: string;
  by: string;
  at: string;
  withdrawn: boolean;
}

export interface PayrollEntry {
  id: string;
  personId: string;
  name: string;
  month: string;
  basicPaise: number;
  allowancesPaise: number;
  deductionsPaise: number;
  netPaise: number;
  note: string | null;
  status: 'DRAFT' | 'PAID';
  paidOn: string | null;
}

export interface PayrollRun {
  month: string;
  people: number;
  netPaise: number;
  paid: number;
  entries: PayrollEntry[];
}

export interface AdmissionFee {
  applicationId: string;
  amountPaise: number;
  status: 'DUE' | 'PAID' | 'WAIVED';
  method: string | null;
  reference: string | null;
  waiveReason: string | null;
  closedOn: string | null;
}

export interface AssessmentFigures {
  yearId: string;
  classes: { section: string; children: number; averagePercent: number | null }[];
  hiddenSmallClasses: number;
  subjects: { subject: string; marks: number; averagePercent: number | null }[];
  terms: { term: string; marks: number; averagePercent: number | null }[];
}
export interface MonthPoint {
  month: string;
  marks: number;
  attended: number;
  percent: number | null;
}
export interface CampusFigures {
  campusId: string;
  campus: string;
  enrolled: number;
  attendancePercent: number | null;
  feesCollectedPercent: number | null;
}
export interface SavedReport {
  id: string;
  name: string;
  rangeDays: number;
}
export interface AnalyticsThreshold {
  metric: 'ATTENDANCE_PERCENT' | 'FEES_COLLECTED_PERCENT' | 'STAFF_ATTENDANCE_PERCENT';
  minPercent: number;
}
export interface AnalyticsAlert {
  metric: string;
  what: string;
  actualPercent: number | null;
  minPercent: number;
}

export interface Payslip {
  id: string;
  name: string;
  employeeNo: string;
  designation: string;
  campus: string;
  month: string;
  basicPaise: number;
  allowancesPaise: number;
  deductionsPaise: number;
  netPaise: number;
  paidOn: string | null;
  note: string | null;
}

export interface PurchaseQuote {
  id: string;
  vendorId: string;
  vendor: string;
  amountPaise: number;
  deliveryDays: number | null;
  note: string | null;
  cheapest: boolean;
  chosen: boolean;
  chosenReason: string | null;
  chosenBy: string | null;
}
export interface PurchaseOrder {
  number: string;
  campus: string;
  vendor: string | null;
  vendorContact: string | null;
  title: string;
  description: string | null;
  category: string;
  amountPaise: number;
  requestedBy: string;
  requestedOn: string;
  approvedBy: string | null;
  status: string;
  deliveryDays: number | null;
  quoteNote: string | null;
}

export interface LedgerEntry {
  kind: 'PAYMENT' | 'REFUND' | 'VENDOR_PAYMENT';
  id: string;
  on: string;
  account: string;
  direction: 'IN' | 'OUT';
  amountPaise: number;
  reference: string | null;
  text: string;
  matched: boolean;
}
export interface Ledger {
  from: string;
  to: string;
  entries: LedgerEntry[];
  accounts: { account: string; inPaise: number; outPaise: number }[];
  inPaise: number;
  outPaise: number;
  netPaise: number;
}
export interface ConsolidatedFinance {
  from: string;
  to: string;
  campuses: { campusId: string; campus: string; inPaise: number; outPaise: number; netPaise: number }[];
  inPaise: number;
  outPaise: number;
  netPaise: number;
}
export interface BankReconciliation {
  from: string;
  to: string;
  lines: {
    id: string;
    onDate: string;
    description: string;
    amountPaise: number;
    reference: string | null;
    matchedKind: string | null;
    matchedId: string | null;
    matchedText: string | null;
    suggestions: { kind: string; id: string; on: string; text: string }[];
  }[];
  unmatchedLines: number;
  unmatchedEntries: number;
  unmatchedLinesPaise: number;
}

export interface LongStay {
  id: string;
  visitorName: string;
  host: string | null;
  checkedInAt: string;
  minutesInside: number;
}

export interface TripReportLine {
  tripId: string;
  name: string;
  destination: string;
  tripDate: string;
  status: string;
  costPaise: number;
  invited: number;
  given: number;
  declined: number;
  noAnswer: number;
  departed: number;
  returned: number;
  notReturned: number;
  consentPercent: number | null;
}

export interface TripReport {
  trips: TripReportLine[];
  totals: {
    trips: number;
    invited: number;
    given: number;
    declined: number;
    noAnswer: number;
    notReturned: number;
  };
}

export interface AchievementCertificate {
  achievementId: string;
  studentName: string;
  activityName: string;
  title: string;
  level: string;
  achievedOn: string;
  note: string | null;
  campusName: string;
  leadName: string | null;
  serial: string;
}

export interface RegisterVisit {
  id: string;
  visitorName: string;
  organisation: string | null;
  purpose: string;
  host: string | null;
  checkedInAt: string;
  checkedOutAt: string | null;
  idChecked: string | null;
}

export interface WorkflowDelegation {
  id: string;
  roleKey: string;
  delegator: string;
  delegate: string;
  mineToEnd: boolean;
  forMe: boolean;
  startsAt: string;
  endsAt: string;
  reason: string | null;
  active: boolean;
}

export interface UnitResource {
  id: string;
  kind: 'LINK' | 'VIDEO' | 'BOOK' | 'WORKSHEET' | 'OTHER';
  title: string;
  url: string | null;
  note: string | null;
  addedBy: string;
  addedAt: string;
  mine: boolean;
}

export interface StandingPass {
  id: string;
  visitorName: string;
  organisation: string | null;
  purpose: string;
  /** 1 is Monday, 7 is Sunday. */
  weekdays: number[];
  validFrom: string;
  validUntil: string;
  host: string;
  status: 'ACTIVE' | 'ENDED';
}

export interface WorkflowRoute {
  id: string;
  fromChainKey: string;
  toChainKey: string;
  minAmountPaise: number;
  requesterRoleKey: string | null;
  status: 'ACTIVE' | 'RETIRED';
  createdAt: string;
}

export interface WorkflowTrigger {
  id: string;
  event: 'COMPLIANCE_OVERDUE' | 'INVOICE_OVERDUE';
  chainKey: string;
  afterDays: number;
  status: 'ACTIVE' | 'RETIRED';
  createdAt: string;
}

export interface GlAccount {
  id: string;
  code: string;
  name: string;
  type: 'ASSET' | 'LIABILITY' | 'EQUITY' | 'INCOME' | 'EXPENSE';
  active: boolean;
}

export interface JournalEntry {
  id: string;
  on: string;
  memo: string;
  reverses: string | null;
  reversedBy: string | null;
  by: string;
  lines: { accountId: string; code: string; name: string; debitPaise: number; creditPaise: number }[];
}

export interface TrialBalance {
  from: string;
  to: string;
  rows: { code: string; name: string; type: string; debitPaise: number; creditPaise: number }[];
  debitPaise: number;
  creditPaise: number;
  balanced: boolean;
}

export interface LibraryItem {
  id: string;
  title: string;
  author: string | null;
  isbn: string | null;
  category: string | null;
  copies: number;
  onLoan: number;
  available: number;
  active: boolean;
}

export interface LibraryLoan {
  id: string;
  itemId: string;
  title: string;
  borrowerId: string;
  borrower: string;
  issuedOn: string;
  dueOn: string;
  renewals: number;
  returnedOn: string | null;
  overdue: boolean;
  daysOverdue: number;
}

export interface FoodMenu {
  id: string;
  date: string;
  meal: string;
  dishes: string;
  allergens: string[];
  served: number;
}

export interface FoodNeed {
  studentId: string;
  student: string;
  avoid: string[];
  diet: string;
  note: string | null;
}

export interface HostelRoom {
  id: string;
  name: string;
  capacity: number;
  occupied: number;
  active: boolean;
}

export interface HostelResident {
  allotmentId: string;
  roomId: string;
  room: string;
  studentId: string;
  student: string;
  since: string;
  outNow: boolean;
}

export interface HostelOuting {
  id: string;
  studentId: string;
  student: string;
  outAt: string;
  expectedBack: string;
  reason: string;
  inAt: string | null;
  late: boolean;
}

export interface HostelRollLine {
  studentId: string;
  student: string;
  room: string;
  outNow: boolean;
  status: string | null;
}

export interface AiStatus {
  enabled: boolean;
  providerConnected: boolean;
}

export interface AiSuggestion {
  id: string;
  kind: string;
  output: string;
  status: string;
  createdAt: string;
}

export interface HealthSummary {
  studentId: string;
  bloodGroup: string | null;
  allergies: string | null;
  conditions: string | null;
  medicines: string | null;
  emergencyFlag: string | null;
  updatedAt: string | null;
}

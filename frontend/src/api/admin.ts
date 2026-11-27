import { api } from './client';

// ── Response types (mirror backend DTOs) ──────────────────────────────────────

export interface UserDto {
  id: number;
  fullName: string;
  email: string;
  role: string;
  employeeCode: string;
  status: string;
  managerId: number | null;
  // Org fields
  departmentId: number | null;
  designationId: number | null;
  locationId: number | null;
  // Employee profile
  employmentType: string | null;
  workMode: string | null;
  joiningDate: string | null;
  shiftId: number | null;
}

export interface AuditLogDto {
  id: number;
  entityType: string;
  entityId: number | null;
  action: string;
  actorId: number | null;
  actorName: string | null;
  /** Raw AppUser.Role enum name — map through ROLE_LABELS (lib/nav.ts) for display. */
  actorRole: string | null;
  beforeValue: string | null;
  afterValue: string | null;
  occurredAt: string;
}

/** KPI strip counts — scoped to whatever filters are currently applied, not the global total. */
export interface AuditSummaryDto {
  total: number;
  create: number;
  update: number;
  delete: number;
  activate: number;
  deactivate: number;
  other: number;
}

export interface AdminStatsDto {
  totalUsers: number;
  activeUsers: number;
  inactiveUsers: number;
  inactiveUserNames: string[];
  usersByRole: Record<string, number>;
  recentAuditEvents: AuditLogDto[];
  auditEventsLast24h: number;
  usersByDepartment: Record<string, number>;
  usersByLocation: Record<string, number>;
  departmentCount: number;
  designationCount: number;
  locationCount: number;
  newUsersLast7Days: number;
  newUserNames: string[];
  eodSubmittedToday: number;
  eodExpectedToday: number;
}

export interface RoleInfoDto {
  key: string;
  displayName: string;
  description: string;
  isReadOnly: boolean;
}

export interface PageDto<T> {
  content: T[];
  totalPages: number;
  totalElements: number;
  number: number;
  size: number;
}

// ── Request payloads ───────────────────────────────────────────────────────────

export interface CreateUserPayload {
  fullName: string;
  email: string;
  role: string;
  employeeCode?: string;
  // Org assignments
  departmentId?: number | null;
  designationId?: number | null;
  locationId?: number | null;
  // Employee profile
  employmentType?: string;
  workMode?: string;
  joiningDate?: string;
  shiftId?: number | null;
  gender?: string;
  // Reporting line
  managerId?: number | null;
}

export interface UserCreateResult {
  user: UserDto;
  tempPassword: string;
}

export interface UpdateUserPayload {
  fullName: string;
  role: string;
  // Org assignments (null = unassign)
  departmentId: number | null;
  designationId: number | null;
  locationId: number | null;
  // Employee profile
  employmentType?: string;
  workMode?: string;
  shiftId?: number | null;
  // Optional — added later; omitted/blank = unchanged
  employeeCode?: string;
  joiningDate?: string;
  // Reporting line
  managerId: number | null;
}

export interface AuditFilters {
  entityType?: string;
  action?: string;
  /** Only meaningful alongside action: 'STATUS_CHANGE' — splits Activate ('ACTIVE') from
   *  Deactivate ('INACTIVE'), which the stored action string alone doesn't distinguish. */
  afterStatus?: string;
  actorId?: number;
  actorName?: string;
  // Comma-separated list of the "name" field inside before/after JSON (see
  // BusinessRuleService.ruleSnapshot) — lets a caller ask for just its own rule's latest row.
  entityNames?: string;
  from?: string;
  to?: string;
  page?: number;
  size?: number;
  /** 'asc' | 'desc' — toggled by the Timestamp column header. Defaults server-side to 'desc'. */
  sort?: string;
}

// ── API helpers ────────────────────────────────────────────────────────────────

export function extractApiError(err: unknown, fallback = 'An unexpected error occurred'): string {
  if (err && typeof err === 'object' && 'response' in err) {
    const r = (err as { response?: { data?: Record<string, unknown> } }).response;
    if (r?.data) {
      const d = r.data;
      if (typeof d.detail === 'string') return d.detail;
      if (typeof d.message === 'string') return d.message;
      if (typeof d.error === 'string' && d.error !== 'Validation failed') return d.error;
    }
  }
  return fallback;
}

export function extractFieldErrors(err: unknown): Record<string, string> {
  if (err && typeof err === 'object' && 'response' in err) {
    const r = (err as { response?: { data?: { fields?: Record<string, string> } } }).response;
    if (r?.data?.fields) return r.data.fields;
  }
  return {};
}

export function isHttpStatus(err: unknown, status: number): boolean {
  if (err && typeof err === 'object' && 'response' in err) {
    return (err as { response?: { status?: number } }).response?.status === status;
  }
  return false;
}

// ── User endpoints ─────────────────────────────────────────────────────────────

export async function listUsers(): Promise<UserDto[]> {
  const res = await api.get<UserDto[]>('/users');
  return res.data;
}

export async function getUser(id: number): Promise<UserDto> {
  const res = await api.get<UserDto>(`/users/${id}`);
  return res.data;
}

/** Empty string means the user has no uploaded photo (falls back to an initials avatar). */
export async function getUserPhoto(id: number): Promise<string> {
  const res = await api.get<{ photoDataUrl: string }>(`/users/${id}/photo`);
  return res.data.photoDataUrl;
}

export interface UserSearchParams {
  q?: string;
  role?: string;
  locationId?: number;
}

// Top-nav workspace search — matches name, email, role, and location (case-insensitive, partial).
export async function searchUsers(params: UserSearchParams): Promise<UserDto[]> {
  const res = await api.get<UserDto[]>('/users/search', { params });
  return res.data;
}

export async function createUser(data: CreateUserPayload): Promise<UserCreateResult> {
  const res = await api.post<UserCreateResult>('/users', data);
  return res.data;
}

export async function updateUser(id: number, data: UpdateUserPayload): Promise<UserDto> {
  const res = await api.patch<UserDto>(`/users/${id}`, data);
  return res.data;
}

export async function setUserStatus(
  id: number,
  status: 'ACTIVE' | 'INACTIVE',
): Promise<UserDto> {
  const res = await api.patch<UserDto>(`/users/${id}/status`, { status });
  return res.data;
}

export async function resetPassword(id: number): Promise<{ message: string; tempPassword: string }> {
  const res = await api.post<{ message: string; tempPassword: string }>(
    `/users/${id}/reset-password`,
  );
  return res.data;
}

// ── Audit log ─────────────────────────────────────────────────────────────────

export async function listAuditLog(filters: AuditFilters): Promise<PageDto<AuditLogDto>> {
  const res = await api.get<PageDto<AuditLogDto>>('/audit', { params: filters });
  return res.data;
}

export async function getAuditEntry(id: number): Promise<AuditLogDto> {
  const res = await api.get<AuditLogDto>(`/audit/${id}`);
  return res.data;
}

/** KPI strip counts — same filter shape as listAuditLog minus page/size/sort. */
export async function getAuditSummary(filters: Omit<AuditFilters, 'page' | 'size' | 'sort'>): Promise<AuditSummaryDto> {
  const res = await api.get<AuditSummaryDto>('/audit/summary', { params: filters });
  return res.data;
}

// ── Roles ──────────────────────────────────────────────────────────────────────

export async function listRoles(): Promise<RoleInfoDto[]> {
  const res = await api.get<RoleInfoDto[]>('/roles');
  return res.data;
}

// ── Admin stats ────────────────────────────────────────────────────────────────

export async function getAdminStats(): Promise<AdminStatsDto> {
  const res = await api.get<AdminStatsDto>('/admin/stats');
  return res.data;
}

// ── Org Masters ────────────────────────────────────────────────────────────────

export interface DepartmentDto {
  id: number;
  name: string;
  active: boolean;
}

export interface ProjectTypeDto {
  id: number;
  name: string;
  /** When set, a project of this type must name its client. */
  requiresClient: boolean;
  active: boolean;
  /** Distinct employees currently allocated to a project of this type. */
  employeeCount: number;
}

export interface CreateProjectTypePayload {
  name: string;
  requiresClient: boolean;
}

export interface DesignationDto {
  id: number;
  title: string;
  active: boolean;
}

export interface OrgLocationDto {
  id: number;
  name: string;
  active: boolean;
}

// The list* functions below take `activeOnly` for the Add/Edit User pickers; the default returns
// every row, inactive included. Checked with `=== true`, not truthiness: they are passed straight
// as a React Query `queryFn`, which hands them a context object as the first argument.
const activeOnlyParams = (activeOnly?: boolean) =>
  activeOnly === true ? { params: { activeOnly: true } } : undefined;

export async function listDepartments(activeOnly?: boolean): Promise<DepartmentDto[]> {
  const res = await api.get<DepartmentDto[]>('/org/departments', activeOnlyParams(activeOnly));
  return res.data;
}

export async function createDepartment(name: string): Promise<DepartmentDto> {
  const res = await api.post<DepartmentDto>('/org/departments', { name });
  return res.data;
}

export async function toggleDepartment(id: number): Promise<DepartmentDto> {
  const res = await api.patch<DepartmentDto>(`/org/departments/${id}`);
  return res.data;
}

export async function listDesignations(activeOnly?: boolean): Promise<DesignationDto[]> {
  const res = await api.get<DesignationDto[]>('/org/designations', activeOnlyParams(activeOnly));
  return res.data;
}

export async function createDesignation(title: string): Promise<DesignationDto> {
  const res = await api.post<DesignationDto>('/org/designations', { title });
  return res.data;
}

export async function toggleDesignation(id: number): Promise<DesignationDto> {
  const res = await api.patch<DesignationDto>(`/org/designations/${id}`);
  return res.data;
}

export async function listLocations(activeOnly?: boolean): Promise<OrgLocationDto[]> {
  const res = await api.get<OrgLocationDto[]>('/org/locations', activeOnlyParams(activeOnly));
  return res.data;
}

export async function createLocation(name: string): Promise<OrgLocationDto> {
  const res = await api.post<OrgLocationDto>('/org/locations', { name });
  return res.data;
}

export async function toggleLocation(id: number): Promise<OrgLocationDto> {
  const res = await api.patch<OrgLocationDto>(`/org/locations/${id}`);
  return res.data;
}

// ── Shift timings (Business Rules) ─────────────────────────────────────────────

export interface ShiftDefinitionDto {
  id: number;
  name: string;
  startTime: string;
  endTime: string;
  /** Hours after endTime the EOD is due; null when no deadline is configured. */
  eodCutoffHours: number | null;
  active: boolean;
  assignedEmployeeCount: number;
}

export async function listShifts(activeOnly?: boolean): Promise<ShiftDefinitionDto[]> {
  const res = await api.get<ShiftDefinitionDto[]>('/admin/business-rules/shifts', activeOnlyParams(activeOnly));
  return res.data;
}

// Fix 2: Delete org master records (FK-safe — backend returns 409 if employees assigned)
export async function deleteDepartment(id: number): Promise<void> {
  await api.delete(`/org/departments/${id}`);
}

// ── Project types ──────────────────────────────────────────────────────────────

export async function listProjectTypes(): Promise<ProjectTypeDto[]> {
  const res = await api.get<ProjectTypeDto[]>('/org/project-types');
  return res.data;
}

export async function createProjectType(data: CreateProjectTypePayload): Promise<ProjectTypeDto> {
  const res = await api.post<ProjectTypeDto>('/org/project-types', data);
  return res.data;
}

export async function toggleProjectType(id: number): Promise<ProjectTypeDto> {
  const res = await api.patch<ProjectTypeDto>(`/org/project-types/${id}`);
  return res.data;
}

/** Backend returns 409 if any project still uses the type. */
export async function deleteProjectType(id: number): Promise<void> {
  await api.delete(`/org/project-types/${id}`);
}

export async function deleteDesignation(id: number): Promise<void> {
  await api.delete(`/org/designations/${id}`);
}

export async function deleteLocation(id: number): Promise<void> {
  await api.delete(`/org/locations/${id}`);
}

// ── Task Categories (V110) ─────────────────────────────────────────────────────

export interface TaskCategoryAdminDto {
  id: number;
  name: string;
  isProductive: boolean;
  active: boolean;
  // EMPLOYEE = Submit EOD, MANAGEMENT = Daily Log, BENCH = Bench Log (Daily Log for an employee with no active project).
  scope: TaskCategoryScope;
}

export type TaskCategoryScope = 'EMPLOYEE' | 'MANAGEMENT' | 'BENCH';

export interface CreateTaskCategoryPayload {
  name: string;
  isProductive: boolean;
  scope: TaskCategoryScope;
}

export async function listAllCategories(): Promise<TaskCategoryAdminDto[]> {
  const res = await api.get<TaskCategoryAdminDto[]>('/task-categories/all');
  return res.data;
}

export async function createTaskCategory(data: CreateTaskCategoryPayload): Promise<TaskCategoryAdminDto> {
  const res = await api.post<TaskCategoryAdminDto>('/task-categories', data);
  return res.data;
}

export async function toggleTaskCategory(id: number): Promise<TaskCategoryAdminDto> {
  const res = await api.patch<TaskCategoryAdminDto>(`/task-categories/${id}/toggle`);
  return res.data;
}

export async function renameTaskCategory(id: number, name: string): Promise<TaskCategoryAdminDto> {
  const res = await api.patch<TaskCategoryAdminDto>(`/task-categories/${id}/rename`, { name });
  return res.data;
}

# ADR 0011: Phase 5c Task Permissions, Delete Semantics, Status Matrix, and Notification Scope

Date: 2026-12-10
Status: Accepted

## Context

During Phase 5c review and SPEC alignment, four design questions required explicit architectural decisions:

1. **Senior role task permissions:** `TeamRole` defines `LEAD`, `SENIOR`, and `ENGINEER` within a team (`PM` is project-wide). The SPEC distinguishes `SENIOR` from `ENGINEER`, and `TaskService` needed an explicit rule for `SENIOR` task management and task deletion.
2. **Task deletion semantics:** Whether `DELETE /api/v1/tasks/{taskId}` is supported, which roles may delete, and how archived teams affect deletion.
3. **Task status transition matrix:** After aligning `TaskStatus` in `V7__task_spec_statuses.sql` to the 6 SPEC statuses (`BACKLOG`, `TODO`, `IN_PROGRESS`, `IN_REVIEW`, `BLOCKED`, `COMPLETED`), the allowed transitions must be documented.
4. **GitHub issue links on tasks:** `tasks` stores `github_pr_url` (`V5`) and `github_pr_number` / `github_repo_id` (`V6`), whereas standalone GitHub issue links (`github_issue_url`) were not added in Phase 5.

## Decisions

1. **Delegated `SENIOR` Permissions:**
   - `SENIOR` members on an active team have delegated task creation, editing (title, description, priority, assignee, GitHub PR URL, status), and deletion permissions within their own active teams, matching `LEAD` for task management.
   - `ENGINEER` members can only update `status` on tasks currently assigned to themselves; any attempt by an `ENGINEER` to create, delete, reassign, edit non-status fields, or update another member's task returns `403 Forbidden`.
   - Non-members of a task's team always receive `404 Not Found`.

2. **Delete Decision:**
   - `DELETE /api/v1/tasks/{taskId}` is implemented as an audited hard delete (`TASK_DELETED` in `audit_logs`) permitted for `PM`, `LEAD`, and `SENIOR` on active teams.
   - `ENGINEER` receives `403 Forbidden`; non-members receive `404 Not Found`; any deletion on an `ARCHIVED` team returns `409 Conflict`.

3. **Status Transition Matrix (`TaskStatus.ALLOWED_TRANSITIONS`):**

| From \ To | `BACKLOG` | `TODO` | `IN_PROGRESS` | `IN_REVIEW` | `BLOCKED` | `COMPLETED` |
|---|---|---|---|---|---|---|
| `BACKLOG` | Yes | Yes | Yes | No | Yes | No |
| `TODO` | Yes | Yes | Yes | Yes | Yes | Yes |
| `IN_PROGRESS` | Yes | Yes | Yes | Yes | Yes | Yes |
| `IN_REVIEW` | No | No | Yes | Yes | Yes | Yes |
| `BLOCKED` | Yes | Yes | Yes | Yes | Yes | No |
| `COMPLETED` | No | No | Yes | Yes | No | Yes |

   Invalid transitions return `409 Conflict`.

4. **Standalone Issue Links Logged as Phase 6 Debt:**
   - Tasks support `github_pr_url`, `github_pr_number`, and `github_repo_id` for pull-request linkage. Standalone `github_issue_url` / issue linkage is deferred and recorded as Phase 6 debt.

5. **Expanded Notification Coverage:**
   - `NotificationOutboxHandler` generates idempotent in-app notifications for `TASK_CREATED`, `TASK_ASSIGNED`, `TASK_STATUS_CHANGED`, `USER_ACTIVATION_EMAIL` (`INVITATION`), `TEAM_MEMBER_ADDED` / `TEAM_MEMBER_ROLE_CHANGED` / `TEAM_MEMBER_REMOVED` / `TEAM_MEMBER_TRANSFERRED` (`TEAM_MEMBERSHIP`), and `TEAM_LEAD_CHANGED` (`LEAD_ASSIGNED`).
   - `GithubRoutingOutboxHandler` wires `notifyUnassignedRepoEvents` on `github_connections` to a PM-scoped `GITHUB_UNASSIGNED_EVENT` notification when an event arrives for an unmapped repository and the toggle is enabled.
   - Remaining SPEC notification types (`CHAT_MESSAGE`, `GITHUB_ACTIVITY`) remain Phase 6 debt.

## Consequences

- `TaskIT` tests all 4 roles (`PM`, `LEAD`, `SENIOR`, `ENGINEER`), non-member `404`, transition/optimistic-lock `409`, and archived-team `409`.
- `MigrationAndSecurityRolesIT` verifies `V7__task_spec_statuses.sql` converts legacy `DONE` rows to `COMPLETED`.

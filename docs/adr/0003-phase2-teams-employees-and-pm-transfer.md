# ADR 0003: Phase 2a Employees, Teams, Lead Rules, Archiving, Leave, and PM Transfer

- **Status:** Accepted
- **Date:** 2026-12-09
- **Context:** Phase 2a implements the employee directory, unlinked employee records and invitation flow, teams with per-team roles, team lead assignment/removal rules, project hierarchy views, employee leave handling, and atomic PM transfer as defined in `docs/SPEC.md` §4 & §8.

## Decisions

1. **Lead-less Teams Allowed on Creation & Default Team Seeding**
   - `POST /api/v1/projects` automatically seeds the 5 default teams (`Frontend`, `Backend`, `Database`, `DevOps`, `QA`) with the PM's `PM` membership row and **no `LEAD` initially**.
   - `POST /api/v1/teams` allows `leadEmployeeId` to be omitted (`null`), creating the team with the PM's `PM` membership row and no lead until `PUT /api/v1/teams/{teamId}/lead` is called.
   - `PUT /api/v1/teams/{teamId}/lead` locks the team row (`PESSIMISTIC_WRITE`), supports teams with no current lead, auto-adds non-members directly as `LEAD`, promotes existing members to `LEAD`, and demotes (or removes via `previousLeadRole = REMOVE`, default `SENIOR`) the previous lead *before* promoting the replacement so `uq_team_active_lead` remains satisfied.

2. **No Unarchive Operation on Teams**
   - `POST /api/v1/teams/{teamId}/archive` transitions a team to `ARCHIVED` and sets `archived_at`. There is no unarchive endpoint.
   - `uq_teams_project_active_name` is a partial unique index (`WHERE status = 'ACTIVE'`), so archiving a team frees its display name for a new active team (with a distinct `slug`), while preserving `ARCHIVED` teams as read-only historical records for members (`409` on mutations, `404` for non-members).

3. **Unlinked (`UNINVITED`) Employees, Directory Scoping, and Leave Behaviour**
   - `POST /api/v1/employees` creates an `UNINVITED` employee (`user_id = NULL`, optional `department` and `github_username`); `POST /api/v1/employees/{id}/invite` links the user account (`PENDING_ACTIVATION`) and transitions the employee to `INVITED`; `POST /api/v1/users/invite` wraps both steps in one transaction.
   - `/api/v1/employees` list/create/update/invite/leave endpoints are `PM`-only; `GET /api/v1/employees/{id}` and `GET /api/v1/employees/me` allow self-read (`403` for other employees). `/api/v1/teams` and `/api/v1/hierarchy` are scoped to the caller's active teams (`404` for non-members).
   - `POST /api/v1/employees/{id}/leave` is blocked (`409`) if the employee is the `PM` (`pm-transfer-required`) or an active `LEAD` of any active team (`lead-reassignment-required`). Otherwise it transitions the employee to `LEFT`, marks all active `team_memberships` and `project_memberships` as `REMOVED`, suspends any linked `users` account, revokes all refresh tokens, and blocks future `reactivate` calls (`409`).

4. **Atomic PM Transfer & Per-Request DB Role Enforcement**
   - `POST /api/v1/projects/current/transfer-pm` locks the project row (`PESSIMISTIC_WRITE`), requires an `ACTIVE` linked user on the target employee (`409` for `UNINVITED`, `INVITED`, `SUSPENDED`, `LEFT`, or self), and rejects active team `LEAD` targets (`409 target-is-team-lead`).
   - Within one transaction, the old PM is demoted globally to `EMPLOYEE` (in `users` and `project_memberships`) and all of their `PM` `team_memberships` rows become `REMOVED`; the target becomes `PM` globally and is added or promoted to `PM` on every team in the project (active and archived).
   - `JwtAuthenticationFilter` loads both `users.status` and `users.global_role` from PostgreSQL on every request so role transfers and suspensions take effect immediately without waiting for JWT expiry.

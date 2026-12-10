# Mock ABC data (Phase 2)

Fake data for `MockAbcGateway`. Nothing here comes from a real ABC instance.

Dates are relative to the gateway's clock, so the data always looks current:
`today`, `today-90d`, `today+30d`, `week-1` (Monday of last week), `week+0` (this week's Monday),
`month+1` (next calendar month). Absolute ISO dates (`2026-12-07`, `2026-12`) work too.

- `projects.json`: projects with health, milestones and tasks.
- `resources.json`: people with role, skills, monthly capacity and allocations per project and month.
  `userId` links a resource to a login (`demo.user` for the console demo, `pat` in tests).
- `timesheets.json`: weekly time sheets. A resource with no time sheet (or only a draft) for a week counts as
  missing for that week.

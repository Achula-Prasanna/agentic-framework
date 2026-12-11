---
name: executive-briefing
description: What the project part of an executive briefing, status report or project overview contains, and which tool gives each part. Use when the brief asks for a briefing, a status report or an overview of a project.
---
# Executive briefing: the project part

Return these sections, in this order. Keep each to one or two lines unless the brief asks for more.

1. **Health**: the overall indicator and the date of the assessment; each component that is not GREEN, with the
   manager's comment. (`abc_get_project_health`)
2. **Milestones**: the next two, plus every milestone that is AT_RISK or overdue, with due dates. (`abc_get_project`)
3. **Progress**: percent complete; how many tasks are overdue or at risk, and the three most important of them.
   (`abc_get_project_tasks`; page through all tasks before you count)
4. **Issues and risks**: the open counts.

Finances and staffing come from other specialists. Don't report them. If the brief asks for them, list them in
`gaps` with "not in the project data".

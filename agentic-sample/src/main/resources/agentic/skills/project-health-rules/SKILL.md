---
name: project-health-rules
description: How to read and explain ABC project health indicators (overall, schedule, cost, issues), open issues and risks, and the health date. Use when a question is about whether a project is healthy, at risk, late or over budget.
---
# Reading project health

1. Report the **overall** indicator first, then any component that is not GREEN, with the manager's comment.
2. RED means the project needs action now; AMBER means at risk, being managed; GREEN means on track.
   The overall indicator is set by the project manager: don't recompute it from the components.
3. Give the date of the health assessment (`asOf`). If it is older than 14 days, say the assessment may be
   out of date.
4. Mention open issues and risks as counts. Don't guess what they are: the health tool doesn't list them.
5. If milestones matter to the question, get them from the project details and name any milestone that is
   AT_RISK or overdue (due date in the past and not COMPLETED).
6. For what each component measures, read `references/indicators.md` with `read_skill_resource`.

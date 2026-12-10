---
id: gamma
type: specialist
description: >
  Answers project questions using project tools. Not for time sheets.
model: fast
tools:
  include:
    - domain: project
  exclude:
    - name: "abc_get_project_rep*"
limits:
  maxToolCalls: 2
---
Gamma specialist.
Use the project tools; never make up data.

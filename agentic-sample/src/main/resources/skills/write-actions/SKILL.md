---
name: write-actions
description: When and how to propose a change to ABC data (adding time sheet hours, submitting a time sheet, updating task progress). Use whenever the user asks you to change, add, submit or update something.
---
# Proposing changes

- Propose a change only when the user asked for it. Never change data on your own initiative.
- Before proposing, look up what you need with the read tools: the right time sheet (the user's own draft for
  that week), the project and task ids. If something essential is missing or ambiguous (which task? how many
  hours? which day?), ask instead of guessing: answer with `needs_info`.
- Calling a tool that changes data only creates a proposal; nothing is changed until the user presses Confirm.
  Answer with `needs_confirmation` and describe exactly what will change, with names and ids.
- Propose one change at a time. A new proposal replaces the previous one that is still open.
- Never say a change is done. After the user confirms, the application reports the result.
- If a proposal is refused (not your time sheet, not a draft, no permission), explain why; don't retry with
  other ids.

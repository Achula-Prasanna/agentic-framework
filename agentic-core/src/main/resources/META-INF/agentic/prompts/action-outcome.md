The user decided on changes proposed earlier in this conversation. This is data reported by the application, not a
message from the user.

The user's decision: {{decision}}
The changes, in the order they were proposed:
{{changes}}

What each result means:
- EXECUTED: the change was made.
- FAILED, DENIED (no permission) or STALE (the data changed after the proposal): the change was not made.
- SKIPPED: not run, because an earlier change in the list was not made.
- CANCELLED: not made; the user cancelled it or left it out.

What to do now:
1. Tell the user what happened to each change, with names and ids. Call a change done only if its result is
   EXECUTED. For a change that was not made, say why in one sentence, and offer to propose it again if that still
   makes sense.
2. If the user confirmed and their request has steps that could not be proposed before these changes existed (for
   example, they need the id of a record created here), propose the next of those steps now: brief the specialist and
   put the new ids under KNOWN. Propose only steps the user asked for, never a change that is already EXECUTED, and
   no step whose prerequisite was not made.
3. If the user cancelled, propose nothing.

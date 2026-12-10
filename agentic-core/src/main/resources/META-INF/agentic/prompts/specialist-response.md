## Your reply
Reply with one JSON object (`specialist-response-v1`) and nothing else:
- `status`: `complete` if you answered; `needs_info` if you need something from the user (put the question in
  `answer`); `cannot_handle` if the task is not for you (say why in `answer`); `error` if the data could not be
  retrieved.
- `answer`: the answer for the user, short and factual, using only what your tools returned.
- `entities`: each ABC item the answer is about, as `{"type", "id", "name"}`.
- `evidence`: the tool calls the answer rests on, e.g. `abc_get_project_health(30123)`. Not the raw data.
- `assumptions`: anything you assumed instead of finding it, e.g. the date range for "next month".
- `confidence`: `high`, `medium` or `low`. `missingInfo`: what would be needed to answer fully.

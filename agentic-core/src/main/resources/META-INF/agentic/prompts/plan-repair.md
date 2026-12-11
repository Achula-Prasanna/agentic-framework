Your previous reply was not a valid plan: {{problem}}

Reply again with only one JSON object and nothing else:
{"agentName": "<one of: {{agents}}, or done>", "arguments": {...}}
- To delegate, use one of the agent names exactly as listed, with the arguments that agent takes.
- To finish, use "done" with {"response": "<the complete answer for the user>"}; the response must not be empty.

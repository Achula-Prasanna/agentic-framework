package io.github.achulaprasanna.agentic.support;

import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.context.UserContext;
import java.time.ZoneId;
import java.util.Locale;

/** Fixed test identities: Phase 2 has no identity resolution. */
public final class TestUsers {

    public static final UserContext PAT = new UserContext("pat", "Pat Example", Locale.US, ZoneId.of("UTC"));

    private TestUsers() {}

    public static RequestContext request(String conversationId) {
        return RequestContext.of(conversationId, PAT);
    }
}

package io.github.achulaprasanna.agentic.context;

import java.time.ZoneId;
import java.util.Locale;
import java.util.Objects;

/**
 * The user a chat turn runs for. Phase 2 has no identity resolution: the host (or the demo) supplies it. From Phase 3
 * it is resolved from the ABC session, and every ABC call runs as this user.
 *
 * @param userId      the ABC user id
 * @param displayName the name shown to the model, so it can address the user
 * @param locale      the user's locale (language, number and date formats)
 * @param timeZone    the user's time zone, so "today", "last week" and "next month" can be resolved
 */
public record UserContext(String userId, String displayName, Locale locale, ZoneId timeZone) {

    public UserContext {
        userId = requireText(userId, "userId");
        displayName = requireText(displayName, "displayName");
        Objects.requireNonNull(locale, "locale");
        Objects.requireNonNull(timeZone, "timeZone");
    }

    static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.strip();
    }
}

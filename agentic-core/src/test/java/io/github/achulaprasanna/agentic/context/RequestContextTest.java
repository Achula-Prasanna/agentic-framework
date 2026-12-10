package io.github.achulaprasanna.agentic.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.ZoneId;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class RequestContextTest {

    private static final UserContext USER = new UserContext(" pat ", "Pat", Locale.US, ZoneId.of("UTC"));

    @Test
    void requiresConversationAndUser() {
        assertThatThrownBy(() -> RequestContext.of(" ", USER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("conversationId");
        assertThatThrownBy(() -> RequestContext.of("c1", null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void userFieldsAreRequiredAndTrimmed() {
        assertThat(USER.userId()).isEqualTo("pat");
        assertThatThrownBy(() -> new UserContext("pat", "", Locale.US, ZoneId.of("UTC")))
                .hasMessageContaining("displayName");
        assertThatThrownBy(() -> new UserContext("pat", "Pat", null, ZoneId.of("UTC")))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new UserContext("pat", "Pat", Locale.US, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void pageIsOptional() {
        RequestContext ctx = RequestContext.of("c1", USER);
        assertThat(ctx.pageContext()).isEmpty();

        RequestContext onProject = ctx.withPage(new PageContext("project", "30123"));
        assertThat(onProject.pageContext()).contains(new PageContext("project", "30123"));
        assertThat(onProject.conversationId()).isEqualTo("c1");
        assertThatThrownBy(() -> new PageContext("project", " ")).hasMessageContaining("entityId");
    }
}

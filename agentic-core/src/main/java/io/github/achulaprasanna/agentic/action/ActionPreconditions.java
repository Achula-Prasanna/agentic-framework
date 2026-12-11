package io.github.achulaprasanna.agentic.action;

import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What the host knows about one or more of its tools that change data: how to describe a proposed call to the user,
 * which items it touches, and how to tell that the data changed between proposal and confirmation. Register as a
 * Spring bean; the first bean that {@linkplain #appliesTo applies to} a tool is used. Without one, the summary is
 * the tool call itself and no version is checked.
 */
public interface ActionPreconditions {

    boolean appliesTo(String toolName);

    /**
     * Called when the action is proposed, as the proposing user.
     *
     * @throws io.github.achulaprasanna.agentic.tool.ToolFailure if the call can't be proposed (e.g. the item doesn't
     *     exist); the model gets the message
     */
    Details describe(String toolName, Map<String, Object> arguments, RequestContext caller);

    /**
     * Called right before executing, as the confirming user.
     *
     * @param versionAtProposal what {@link #describe} returned as {@link Details#version()}
     * @return why the action must not run any more (the data changed), or empty if it still applies
     */
    Optional<String> staleReason(String toolName, Map<String, Object> arguments, RequestContext caller,
            String versionAtProposal);

    /**
     * @param summary  what will happen, for the confirmation card ("Add 6 h to 'Design' on Apollo, 9 Dec")
     * @param entities the items it changes, for links
     * @param version  a version of the data it is based on, or {@code null}
     */
    record Details(String summary, List<EntityRef> entities, String version) {}
}

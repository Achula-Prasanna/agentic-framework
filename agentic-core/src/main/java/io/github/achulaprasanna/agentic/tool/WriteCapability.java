package io.github.achulaprasanna.agentic.tool;

/**
 * The right to execute tools that change data. {@link ToolCatalog} issues exactly one, at startup, to the component
 * that executes confirmed actions ({@code ActionService}); everyone else only ever sees executors of such tools that
 * refuse to run. This makes "no write without a confirmed action" a property of the code, not of a convention.
 */
public final class WriteCapability {

    private final ToolCatalog catalog;

    WriteCapability(ToolCatalog catalog) {
        this.catalog = catalog;
    }

    boolean issuedBy(ToolCatalog other) {
        return catalog == other;
    }
}

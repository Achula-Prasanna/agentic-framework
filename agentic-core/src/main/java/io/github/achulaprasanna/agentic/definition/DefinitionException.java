package io.github.achulaprasanna.agentic.definition;

import java.util.List;

/** Thrown at startup when agent definitions cannot be loaded or are invalid. Messages always name the file. */
public class DefinitionException extends RuntimeException {

    private final List<String> problems;

    public DefinitionException(String message) {
        this(message, (Throwable) null);
    }

    public DefinitionException(String message, Throwable cause) {
        super(message, cause);
        this.problems = List.of(message);
    }

    public DefinitionException(List<String> problems) {
        super("Invalid agent definitions:\n  - " + String.join("\n  - ", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}

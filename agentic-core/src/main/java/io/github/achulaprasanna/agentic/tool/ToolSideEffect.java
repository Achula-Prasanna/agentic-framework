package io.github.achulaprasanna.agentic.tool;

/** Whether a tool only reads data or changes it. Declared by the tool in its metadata ({@code abc.sideEffect}). */
public enum ToolSideEffect {
    READ,
    WRITE
}

package dev.runrender.engine.definition;

/**
 * Structured validation diagnostic emitted by {@link SkillPreprocessor}, {@link SkillJsonReader},
 * and {@link SkillValidator} for multi-error datapack compilation and {@code /skill validate}.
 */
public record Diagnostic(
        Severity severity,
        String skillId,
        String jsonPath,
        String message
) {
    public enum Severity {
        ERROR,
        WARNING
    }

    public Diagnostic {
        severity = severity == null ? Severity.ERROR : severity;
        skillId = skillId == null || skillId.isBlank() ? "<unknown>" : skillId;
        jsonPath = jsonPath == null || jsonPath.isBlank() ? "$" : jsonPath;
        message = message == null ? "" : message;
    }

    public boolean isError() {
        return severity == Severity.ERROR;
    }

    public String format() {
        return "[" + severity + "] " + skillId + " @ " + jsonPath + ": " + message;
    }
}

package dev.runrender.model;

/** Typed error emitted during VDF validation or deterministic runtime expression evaluation. */
public final class VdfException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final String code;
    private final String path;

    public VdfException(String code, String path, String message) {
        super(code + " at " + path + ": " + message);
        this.code = code;
        this.path = path;
    }

    public String code() { return code; }
    public String path() { return path; }
}

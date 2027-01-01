package com.kitechsoftware.kivo;

public final class KivoException extends RuntimeException {
    public record Span(int start, int end) {}
    private final String code, phase, source;
    private final Span span;
    public KivoException(String code, String phase, String message, Span span, String source) {
        super(message);
        this.code = code; this.phase = phase; this.span = span; this.source = source;
    }
    public String code() { return code; }
    public String phase() { return phase; }
    public String source() { return source; }
    public Span span() { return span; }
    static KivoException error(String code, String phase, String message) {
        return new KivoException("KIVO_" + code, phase, message, null, null);
    }
    static KivoException error(String code, String phase, String message, Syntax.Token token) {
        return new KivoException("KIVO_" + code, phase, message, token.span(), "<input>");
    }
}

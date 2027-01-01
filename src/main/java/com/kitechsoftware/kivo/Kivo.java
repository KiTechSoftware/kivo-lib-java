package com.kitechsoftware.kivo;

import java.io.IOException;
import java.util.*;

public final class Kivo {
    private Kivo() {}
    public record Resource(String identity, String content) {}
    @FunctionalInterface public interface Resolver {
        Resource resolve(String from, String path, String kind) throws IOException, SecurityException;
    }
    public record SchemaAssociation(Value value, String location) {}
    public record Document(Value root, List<SchemaAssociation> schemas) {
        public Document { schemas=List.copyOf(schemas); }
    }
    public record Source(String text, Limits limits) {}
    public enum FormatMode { STANDARD, INLINE, COMPACT }
    public static Source parseSource(String text) { return parseSource(text, new Limits()); }
    public static Source parseSource(String text, Limits limits) {
        new Parser(Syntax.scan(text, limits), limits).statements();
        return new Source(text, limits);
    }
    public static Document read(String text) { return read(text, new Limits(), null, "<input>", "1.0"); }
    public static Document read(String text, Limits limits, Resolver resolver, String identity, String version) {
        if (!version.equals("1.0")) throw KivoException.error("VERSION","resolve","unsupported specification version");
        return new Reader(limits,resolver).read(text,identity);
    }
    public static Document resolveSource(Source source, Resolver resolver, String identity) {
        return read(source.text(),source.limits(),resolver,identity,"1.0");
    }
    public static String canonical(Value value) { return Values.canonical(value,new Limits()); }
    public static String canonical(Value value, Limits limits) { return Values.canonical(value,limits); }
    public static com.fasterxml.jackson.databind.node.ObjectNode envelope(Value value) { return Values.envelope(value); }
    public static String format(String source, FormatMode mode) { return Formatting.format(source,mode,new Limits()); }
    public static String format(String source, FormatMode mode, Limits limits) { return Formatting.format(source,mode,limits); }
    public static List<Validation.Diagnostic> validate(Document doc) { return Validation.validate(doc,List.of(),new Limits(),null,"<input>"); }
    public static List<Validation.Diagnostic> validate(Document doc,List<Value> schemas,Limits limits,Resolver resolver,String identity) {
        return Validation.validate(doc,schemas,limits,resolver,identity);
    }
    public static List<Validation.Diagnostic> validateJson(Document doc,com.fasterxml.jackson.databind.JsonNode schema,String mapping,
                                                           Limits limits,Resolver resolver,String identity) {
        return JsonValidation.validate(doc,schema,mapping,limits,resolver,identity);
    }
}

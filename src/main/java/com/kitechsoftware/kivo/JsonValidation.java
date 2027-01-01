package com.kitechsoftware.kivo;

import java.io.*;
import java.math.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.google.re2j.Pattern;
import com.networknt.schema.*;
import com.networknt.schema.resource.*;
import com.kitechsoftware.kivo.Value.*;
import com.kitechsoftware.kivo.Kivo.*;
import com.kitechsoftware.kivo.Validation.*;
import static com.kitechsoftware.kivo.KivoException.error;

final class JsonValidation {
    private static final ObjectMapper JSON=new ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS);
    private static final JsonNodeFactory N=JsonNodeFactory.instance;
    private static JsonNode value(Value v) {
        if(!v.attributes().isEmpty())throw error("REPRESENTATION","validate","attributes cannot map to JSON");
        return switch(v) {
            case Obj o -> {
                var n=N.objectNode();
                o.properties().forEach((k,x)->{
                    if(!k.namespace().isEmpty())throw error("REPRESENTATION","validate","namespaces cannot map to JSON");
                    n.set(k.local(),value(x));
                });yield n;
            }
            case Arr a -> {
                var n=N.arrayNode();
                for(var x:a.items()) {
                    if(x.name()!=null)throw error("REPRESENTATION","validate","named elements cannot map to JSON");
                    n.add(value(x.value()));
                }yield n;
            }
            case Str s -> N.textNode(s.value());
            case Num n -> {
                String s=n.value();boolean neg=s.startsWith("-");String u=neg?s.substring(1):s;
                if(u.startsWith("0x")) {
                    var x=new BigInteger(u.substring(2),16);yield N.numberNode(neg?x.negate():x);
                }
                yield N.numberNode(new BigDecimal(s));
            }
            case Bool b -> N.booleanNode(b.value());case Nil n -> N.nullNode();
        };
    }
    private static void shape(JsonNode s,int depth,Limits l) {
        if(depth>l.nesting())throw error("RESOURCE","schema","schema nesting exceeded");
        if(s.isBoolean())return;
        if(!s.isObject())throw error("SCHEMA","schema","invalid JSON schema");
        var type=s.get("type");var types=Set.of("null","boolean","object","array","number","integer","string");
        if(type!=null) {
            var names=new ArrayList<JsonNode>();if(type.isArray())type.forEach(names::add);else names.add(type);
            var seen=new HashSet<String>();
            if(names.isEmpty())throw error("SCHEMA","schema","invalid JSON schema type");
            for(var n:names)if(!n.isTextual() || !types.contains(n.asText()) || !seen.add(n.asText()))
                throw error("SCHEMA","schema","invalid JSON schema type");
        }
        for(String k:List.of("properties","patternProperties","dependentSchemas","$defs"))if(s.has(k)) {
            var children=s.get(k);if(!children.isObject())throw error("SCHEMA","schema","invalid schema map");
            for(var child:children)shape(child,depth+1,l);
        }
        for(String k:List.of("allOf","anyOf","oneOf","prefixItems"))if(s.has(k)) {
            var children=s.get(k);if(!children.isArray() || children.isEmpty())throw error("SCHEMA","schema","invalid schema array");
            for(var child:children)shape(child,depth+1,l);
        }
        for(String k:List.of("items","contains","not","if","then","else","additionalProperties",
            "unevaluatedProperties","unevaluatedItems","propertyNames"))if(s.has(k))shape(s.get(k),depth+1,l);
    }
    private static JsonNode anchor(JsonNode n,String a) {
        if(n.isObject() && (n.path("$anchor").asText().equals(a) || n.path("$dynamicAnchor").asText().equals(a)))return n;
        if(n.isContainerNode())for(var child:n){var found=anchor(child,a);if(found!=null)return found;}
        return null;
    }
    private record Marker(JsonNode schema,JsonNode value) {}
    private static final class Budget {
        final JsonNode root;final Limits l;long applications,work;final Set<Marker> active=new HashSet<>();
        Budget(JsonNode r,Limits l){root=r;this.l=l;}
        void visit(JsonNode s,JsonNode v,int depth) {
            if(++applications>l.schemaApplications() || depth>l.nesting())throw error("RESOURCE","validate","schema application budget exceeded");
            if(!s.isObject())return;
            var marker=new Marker(s,v);
            if(!active.add(marker))throw error("RESOURCE","validate","recursive schema application");
            try {
                for(String key:List.of("$ref","$dynamicRef")) {
                    String ref=s.path(key).asText("");
                    if(ref.equals("#"))visit(root,v,depth+1);
                    else if(ref.startsWith("#/")) {var target=root.at(ref.substring(1));if(!target.isMissingNode())visit(target,v,depth+1);}
                    else if(ref.startsWith("#") && ref.length()>1) {var target=anchor(root,ref.substring(1));if(target!=null)visit(target,v,depth+1);}
                }
                for(String key:List.of("allOf","anyOf","oneOf"))if(s.path(key).isArray())
                    for(var child:s.path(key))visit(child,v,depth+1);
                for(String key:List.of("not","if","then","else"))if(s.has(key))visit(s.get(key),v,depth+1);
                if(v.isObject() && s.path("properties").isObject()) {
                    var it=s.get("properties").fields();
                    while(it.hasNext()){var e=it.next();if(v.has(e.getKey()))visit(e.getValue(),v.get(e.getKey()),depth+1);}
                }
                if(v.isArray())for(int i=0;i<v.size();i++) {
                    var prefix=s.path("prefixItems");
                    var child=prefix.isArray() && i<prefix.size()?prefix.get(i):s.get("items");
                    if(child!=null)visit(child,v.get(i),depth+1);
                    if(s.has("contains"))visit(s.get("contains"),v.get(i),depth+1);
                }
                if(v.isTextual() && s.path("pattern").isTextual()) {
                    work+=(long)(s.path("pattern").asText().length()+1)*(v.asText().length()+1);
                    if(work>l.patternWork())throw error("RESOURCE","validate","pattern work exceeded");
                }
            } finally {active.remove(marker);}
        }
    }
    static List<Diagnostic> validate(Document doc,JsonNode schema,String mapping,Limits limits,Resolver resolver,String identity) {
        if(!"json-compatible".equals(mapping))throw error("REPRESENTATION","validate","explicit JSON mapping required");
        if(schema.toString().getBytes(StandardCharsets.UTF_8).length>limits.sourceBytes())
            throw error("RESOURCE","schema","schema source limit exceeded");
        var instance=value(doc.root());
        String dialect=schema.path("$schema").asText("https://json-schema.org/draft/2020-12/schema").replaceFirst("#$","");
        if(!dialect.equals("https://json-schema.org/draft/2020-12/schema"))throw error("SCHEMA","schema","unsupported JSON schema dialect");
        shape(schema,0,limits);new Budget(schema,limits).visit(schema,instance,0);
        SchemaLoader loader=iri->{
            if(resolver==null)throw error("AUTHORITY","schema","external schema access denied");
            Resource r;
            try{r=resolver.resolve(identity,iri.toString(),"schema");}
            catch(SecurityException e){throw error("AUTHORITY","schema","schema access denied");}
            catch(IOException e){throw error("IMPORT","schema","schema unavailable");}
            return ()->new ByteArrayInputStream(r.content().getBytes(StandardCharsets.UTF_8));
        };
        var factory=JsonSchemaFactory.builder(JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012))
            .schemaLoaders(b->b.add(loader)).build();
        var config=SchemaValidatorsConfig.builder().regularExpressionFactory(expression->{
            var pattern=Pattern.compile(expression);
            return text->pattern.matcher(text).find();
        }).build();
        Set<ValidationMessage> errors;
        try{errors=factory.getSchema(schema,config).validate(instance);}
        catch(Exception e) {
            for(Throwable cause=e;cause!=null;cause=cause.getCause())if(cause instanceof KivoException k)throw k;
            throw error("SCHEMA","schema","JSON schema evaluation failed");
        }
        var out=new ArrayList<Diagnostic>();
        for(var e:errors) {
            var path=new ArrayList<PathStep>();var loc=e.getInstanceLocation();
            for(int i=0;i<loc.getNameCount();i++) {
                Object part=loc.getElement(i);
                path.add(part instanceof Integer n?new PathStep(n):new PathStep("property",new Name(String.valueOf(part))));
            }
            if(e.getType().equals("required") && e.getProperty()!=null)path.add(new PathStep("property",new Name(e.getProperty())));
            out.add(new Diagnostic("KIVO_VALIDATION","validate",path,"constraint failed: "+e.getType(),e.getType()));
        }
        out.sort(Comparator.comparing((Diagnostic d)->d.path().toString()).thenComparing(Diagnostic::constraint));
        return List.copyOf(out);
    }
}

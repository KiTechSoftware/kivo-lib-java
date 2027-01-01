package com.kitechsoftware.kivo;

import java.math.*;
import java.util.*;
import com.google.re2j.Pattern;
import com.kitechsoftware.kivo.Value.*;
import com.kitechsoftware.kivo.Kivo.*;
import static com.kitechsoftware.kivo.KivoException.error;

public final class Validation {
    private Validation() {}
    public record PathStep(String kind,Name name,Integer index) {
        PathStep(String kind,Name name){this(kind,name,null);}
        PathStep(int index){this("index",null,index);}
    }
    public record Diagnostic(String code,String phase,List<PathStep> path,String message,String constraint) {
        public Diagnostic {path=List.copyOf(path);}
    }
    private static final Set<String> TYPES=Set.of("object","array","string","number","integer","decimal","boolean","null");
    private static final Set<String> KEYS=Set.of("type","attributes","additionalAttributes","required","enum","default",
        "properties","additionalProperties","dependentRequired","minimum","maximum","exclusiveMinimum","exclusiveMaximum",
        "minLength","maxLength","pattern","minItems","maxItems","uniqueItems","items","elementNames","additionalElementNames");
    private static Value field(Value v,String key){return v instanceof Obj o?o.get(key):null;}
    private static String string(Value v){return v instanceof Str s?s.value():null;}
    private static boolean bool(Value v){return v instanceof Bool b && b.value();}
    private static BigDecimal numeric(Value v) {
        if(!(v instanceof Num n))return null;
        String s=n.value();boolean neg=s.startsWith("-");String unsigned=neg?s.substring(1):s;
        if(unsigned.startsWith("0x")) {
            var x=new BigDecimal(new BigInteger(unsigned.substring(2),16));return neg?x.negate():x;
        }
        return new BigDecimal(s);
    }
    private static boolean matches(String t,Value v) {
        return switch(t) {
            case "object" -> v instanceof Obj;case "array" -> v instanceof Arr;case "string" -> v instanceof Str;
            case "number" -> v instanceof Num;case "boolean" -> v instanceof Bool;case "null" -> v instanceof Nil;
            case "integer" -> numeric(v)!=null && numeric(v).stripTrailingZeros().scale()<=0;
            case "decimal" -> numeric(v)!=null && numeric(v).stripTrailingZeros().scale()>0;default -> false;
        };
    }
    private static KivoException bad(String message){return error("SCHEMA","schema",message);}
    private static List<String> types(Value v) {
        if(v instanceof Str s)return List.of(s.value());
        if(v instanceof Arr a) {
            var out=new ArrayList<String>();
            for(var x:a.items()){String s=string(x.value());if(x.name()!=null || s==null)throw bad("invalid type");out.add(s);}
            return out;
        }
        throw bad("invalid type");
    }
    private static Name dependency(Value v,Obj schema) {
        String s=string(v);if(s==null)throw bad("invalid dependency");
        int colon=s.indexOf(':');if(colon<0)return new Name(s);
        String uri=schema.namespaceBindings().get(s.substring(0,colon));
        if(uri==null)throw bad("unknown dependency namespace");
        return new Name(uri,s.substring(colon+1));
    }
    private static <T> List<T> plus(List<T> a,T b){var p=new ArrayList<>(a);p.add(b);return p;}
    private record Default(Value value,Value schema) {}
    private static final class Engine {
        final Limits limits;final List<Diagnostic> out=new ArrayList<>();final List<Default> defaults=new ArrayList<>();
        long applications,work;
        Engine(Limits l){limits=l;}
        void check(Value s,boolean child,int depth) {
            if(depth>limits.nesting())throw error("RESOURCE","schema","schema nesting exceeded");
            if(!(s instanceof Obj obj))throw bad("schema must be an object");
            Value tv=obj.get("type");List<String> ts=tv==null?List.of():types(tv);
            if(tv!=null && (ts.isEmpty() || new HashSet<>(ts).size()!=ts.size() || !TYPES.containsAll(ts)))throw bad("invalid type");
            for(var entry:new TreeMap<>(obj.properties()).entrySet()) {
                var n=entry.getKey();var v=entry.getValue();String k=n.local();
                if(!n.namespace().isEmpty() || !KEYS.contains(k))throw bad("unknown schema keyword");
                Set<String> group=switch(k) {
                    case "properties","additionalProperties","dependentRequired" -> Set.of("object");
                    case "minimum","maximum","exclusiveMinimum","exclusiveMaximum" -> Set.of("number","integer","decimal");
                    case "minLength","maxLength","pattern" -> Set.of("string");
                    case "minItems","maxItems","uniqueItems","items","elementNames","additionalElementNames" -> Set.of("array");
                    default -> Set.of();
                };
                if(!ts.isEmpty() && !group.isEmpty() && Collections.disjoint(ts,group))throw bad("incompatible constraint");
                switch(k) {
                    case "required" -> {if(!child || !(v instanceof Bool))throw bad("invalid required");}
                    case "additionalProperties","additionalAttributes","additionalElementNames","uniqueItems" -> {
                        if(!(v instanceof Bool))throw bad("expected boolean");
                    }
                    case "minimum","maximum","exclusiveMinimum","exclusiveMaximum" -> {if(!(v instanceof Num))throw bad("expected number");}
                    case "minLength","maxLength","minItems","maxItems" -> {
                        if(!matches("integer",v) || numeric(v).signum()<0)throw bad("invalid size");
                    }
                    case "pattern" -> checkPattern(string(v));
                    case "properties","attributes","elementNames" -> {
                        if(!(v instanceof Obj m))throw bad("invalid schema map");
                        for(var x:m.properties().values())check(x,!k.equals("elementNames"),depth+1);
                    }
                    case "items" -> check(v,false,depth+1);
                    case "enum" -> {
                        if(!(v instanceof Arr a) || a.items().isEmpty())throw bad("invalid enum");
                        var seen=new HashSet<String>();
                        for(var x:a.items())if(x.name()!=null || !seen.add(Values.canonical(x.value(),limits)))throw bad("invalid enum");
                    }
                    case "dependentRequired" -> {
                        if(!(v instanceof Obj m))throw bad("invalid dependency");
                        for(var x:m.properties().values()) {
                            if(!(x instanceof Arr a))throw bad("invalid dependency");
                            var names=new HashSet<Name>();
                            for(var item:a.items())if(item.name()!=null || !names.add(dependency(item.value(),obj)))throw bad("duplicate dependency");
                        }
                    }
                }
            }
            for(var pair:List.of(List.of("minLength","maxLength"),List.of("minItems","maxItems"),List.of("minimum","maximum"),
                List.of("exclusiveMinimum","maximum"),List.of("minimum","exclusiveMaximum"),List.of("exclusiveMinimum","exclusiveMaximum"))) {
                var x=numeric(obj.get(pair.get(0)));var y=numeric(obj.get(pair.get(1)));
                if(x!=null && y!=null && (x.compareTo(y)>0 || x.compareTo(y)==0 && pair.stream().anyMatch(k->k.startsWith("exclusive"))))
                    throw bad("inverted bounds");
            }
            if(obj.get("default")!=null)defaults.add(new Default(obj.get("default"),s));
        }
        void checkPattern(String p) {
            if(p==null)throw bad("invalid pattern");
            if(p.codePointCount(0,p.length())>limits.patternLength())throw error("RESOURCE","schema","pattern length exceeded");
            boolean escaped=false;char previous=0;
            for(char c:p.toCharArray()) {
                if(escaped) {if("\\.[](){}?*+|^$-".indexOf(c)<0)throw bad("invalid portable escape");escaped=false;}
                else {
                    if(c=='\\')escaped=true;
                    if(c=='|' && (previous==0 || previous=='(' || previous=='|'))throw bad("empty pattern branch");
                    if("?*+{".indexOf(c)>=0 && previous=='^')throw bad("quantified anchor");
                }
                previous=c;
            }
            if(escaped || previous=='|')throw bad("invalid pattern");
            var m=java.util.regex.Pattern.compile("\\{([0-9]+)(?:,([0-9]*))?}").matcher(p);
            while(m.find())for(int i=1;i<=2;i++)if(m.group(i)!=null && !m.group(i).isEmpty()) {
                var n=new BigInteger(m.group(i));if(n.compareTo(BigInteger.valueOf(limits.patternRepetition()))>0)
                    throw error("RESOURCE","schema","pattern repetition exceeded");
            }
            try{Pattern.compile(p);}catch(Exception e){throw bad("invalid pattern");}
        }
        void violation(List<PathStep> p,String k){out.add(new Diagnostic("KIVO_VALIDATION","validate",p,"constraint failed: "+k,k));}
        void walk(Value v,Value s,List<PathStep> p) {
            if(++applications>limits.schemaApplications())throw error("RESOURCE","validate","validation budget exceeded");
            var type=field(s,"type");if(type!=null && types(type).stream().noneMatch(t->matches(t,v)))violation(p,"type");
            if(field(s,"enum") instanceof Arr en && en.items().stream().noneMatch(x->Values.canonical(x.value(),limits).equals(Values.canonical(v,limits))))violation(p,"enum");
            for(String k:List.of("minimum","maximum","exclusiveMinimum","exclusiveMaximum")) {
                var x=numeric(v);var y=numeric(field(s,k));if(x==null || y==null)continue;
                int c=x.compareTo(y);
                if(switch(k){case "minimum" -> c<0;case "maximum" -> c>0;case "exclusiveMinimum" -> c<=0;default -> c>=0;})violation(p,k);
            }
            for(String k:List.of("minLength","maxLength","minItems","maxItems")) {
                var bound=numeric(field(s,k));if(bound==null)continue;
                int n;
                if(v instanceof Str x && k.endsWith("Length"))n=x.value().codePointCount(0,x.value().length());
                else if(v instanceof Arr a && k.endsWith("Items"))n=a.items().size();else continue;
                int cmp=BigDecimal.valueOf(n).compareTo(bound);
                if(k.startsWith("min")?cmp<0:cmp>0)violation(p,k);
            }
            String pat=string(field(s,"pattern"));
            if(pat!=null && v instanceof Str x) {
                work+=(long)(pat.length()+1)*(x.value().length()+1);
                if(work>limits.patternWork())throw error("RESOURCE","schema","pattern work exceeded");
                if(!Pattern.compile(pat).matcher(x.value()).find())violation(p,"pattern");
            }
            if(v instanceof Arr a) {
                if(bool(field(s,"uniqueItems"))) {
                    var seen=new HashSet<String>();
                    for(var x:a.items())if(!seen.add(String.valueOf(x.name())+":"+Values.canonical(x.value(),limits))) {violation(p,"uniqueItems");break;}
                }
                var item=field(s,"items");var names=field(s,"elementNames") instanceof Obj o?o.properties():Map.<Name,Value>of();
                for(int i=0;i<a.items().size();i++) {
                    var x=a.items().get(i);var q=plus(p,new PathStep(i));
                    if(item!=null)walk(x.value(),item,q);
                    var named=x.name()==null?null:names.get(x.name());
                    if(named!=null)walk(x.value(),named,q);
                    else if(x.name()!=null && field(s,"additionalElementNames") instanceof Bool b && !b.value())violation(q,"additionalElementNames");
                }
            }
            for(String key:List.of("properties","attributes")) {
                String kind=key.equals("properties")?"property":"attribute";
                String extra=key.equals("properties")?"additionalProperties":"additionalAttributes";
                Map<Name,Value> actual=key.equals("properties")?(v instanceof Obj o?o.properties():null):v.attributes();
                if(actual==null)continue;
                var declared=field(s,key) instanceof Obj o?o.properties():Map.<Name,Value>of();
                for(var e:new TreeMap<>(declared).entrySet()) {
                    var q=plus(p,new PathStep(kind,e.getKey()));
                    if(actual.containsKey(e.getKey()))walk(actual.get(e.getKey()),e.getValue(),q);
                    else if(bool(field(e.getValue(),"required")))violation(q,"required");
                }
                if(field(s,extra) instanceof Bool b && !b.value()) {
                    var names=new TreeSet<>(actual.keySet());names.removeAll(declared.keySet());
                    for(var n:names)violation(plus(p,new PathStep(kind,n)),extra);
                }
            }
            if(field(s,"dependentRequired") instanceof Obj deps && v instanceof Obj obj && s instanceof Obj schema) {
                for(var e:new TreeMap<>(deps.properties()).entrySet())if(obj.properties().containsKey(e.getKey()))
                    for(var x:((Arr)e.getValue()).items()) {
                        var name=dependency(x.value(),schema);
                        if(!obj.properties().containsKey(name))violation(plus(p,new PathStep("property",name)),"dependentRequired");
                    }
            }
        }
    }
    static List<Diagnostic> validate(Document doc,List<Value> extra,Limits limits,Resolver resolver,String identity) {
        var schemas=new ArrayList<Value>();
        for(var a:doc.schemas()) {
            if(a.value()!=null)schemas.add(a.value());
            else {
                if(resolver==null)throw error("AUTHORITY","schema","external access denied");
                Resource r;
                try{r=resolver.resolve(identity,a.location(),"schema");}
                catch(SecurityException e){throw error("AUTHORITY","schema","schema access denied");}
                catch(java.io.IOException e){throw error("IMPORT","schema","resource unavailable");}
                schemas.add(Kivo.read(r.content(),limits,resolver,r.identity(),"1.0").root());
            }
        }
        schemas.addAll(extra);var e=new Engine(limits);
        for(var s:schemas)e.check(s,false,0);
        for(var d:e.defaults){e.walk(d.value,d.schema,List.of());if(!e.out.isEmpty())throw bad("default does not satisfy schema");}
        for(var s:schemas)e.walk(doc.root(),s,List.of());
        e.out.sort(Comparator.comparing((Diagnostic d)->d.path().stream().map(x->x.kind()+":"+
            (x.name()==null?"":x.name().namespace()+":"+x.name().local())+":"+String.format(Locale.ROOT,"%010d",x.index()==null?0:x.index()))
            .reduce("",(a,b)->a+"/"+b)).thenComparing(Diagnostic::constraint));
        return List.copyOf(e.out);
    }
}

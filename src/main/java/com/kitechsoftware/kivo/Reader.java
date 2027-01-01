package com.kitechsoftware.kivo;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.kitechsoftware.kivo.Value.*;
import com.kitechsoftware.kivo.Parser.*;
import com.kitechsoftware.kivo.Syntax.Token;
import com.kitechsoftware.kivo.Kivo.*;
import static com.kitechsoftware.kivo.KivoException.error;

final class Reader {
    private static final Map<Name,Value> EMPTY=Map.of();
    private final Limits limits; private final Resolver resolver;
    private long visits,expanded,aggregateBytes,aggregateTokens;
    private int evaluationDepth,imports;
    private final List<SchemaAssociation> schemas=new ArrayList<>();
    private final Set<String> active=new HashSet<>();
    private final Map<String,Map<String,Binding>> cache=new HashMap<>();
    private final Map<String,Integer> heights=new HashMap<>();
    private static final class Binding {
        final Expr expr;final Scope scope;int state;Value value;
        Binding(Expr e,Scope s){expr=e;scope=s;}
    }
    private static final class Scope {
        final Scope parent;final String identity;final int depth;
        final Map<String,Binding> definitions=new HashMap<>();
        final Map<String,String> namespaces=new HashMap<>();
        final Map<String,Map<String,Binding>> aliases=new HashMap<>();
        Scope(Scope p,String i,int d){parent=p;identity=i;depth=d;}
        Binding definition(String n){return definitions.containsKey(n)?definitions.get(n):parent==null?null:parent.definition(n);}
        String namespace(String n){return namespaces.containsKey(n)?namespaces.get(n):parent==null?null:parent.namespace(n);}
        Map<String,Binding> alias(String n){return aliases.containsKey(n)?aliases.get(n):parent==null?null:parent.alias(n);}
        Name name(Name n) {
            if(n.namespace().isEmpty())return n;
            String uri=namespace(n.namespace());
            if(uri==null)throw error("NAMESPACE","resolve","unknown namespace prefix");
            return new Name(uri,n.local());
        }
    }
    private record Result(Value root,Map<String,Binding> exports) {}
    Reader(Limits l,Resolver r){limits=l;resolver=r;}
    private void charge(long n,long size) {
        visits+=n;expanded+=size;
        if(visits>limits.visits() || expanded>limits.expansionBytes())throw error("RESOURCE","resolve","resolution budget exceeded");
    }
    private void charge(){charge(1,0);}
    private KivoException locate(KivoException e,Scope s,Token t) {
        if(e.span()==null)return new KivoException(e.code(),e.phase(),e.getMessage(),t.span(),s.identity);
        if("<input>".equals(e.source()) && !s.identity.equals("<input>"))
            return new KivoException(e.code(),e.phase(),e.getMessage(),e.span(),s.identity);
        return e;
    }
    Document read(String text,String identity) {
        active.add(identity);var result=document(text,identity,0);
        charge(0,Values.canonical(result.root,limits).getBytes(StandardCharsets.UTF_8).length);
        return new Document(result.root,schemas);
    }
    private Result document(String text,String identity,int depth) {
        if(depth>limits.importDepth())throw error("RESOURCE","resolve","import depth exceeded");
        var tokens=Syntax.scan(text,limits);
        aggregateBytes+=text.getBytes(StandardCharsets.UTF_8).length;
        aggregateTokens+=tokens.stream().filter(t->!Set.of("nl","comment","eof").contains(t.kind())).count();
        if(aggregateBytes>limits.aggregateBytes() || aggregateTokens>limits.aggregateTokens())
            throw error("RESOURCE","resolve","aggregate source budget exceeded");
        var statements=new Parser(tokens,limits).statements();var s=new Scope(null,identity,depth);
        collect(statements,s);var root=members(statements,s,true);
        var exports=new HashMap<String,Binding>();
        for(var st:statements)if(st.exported()) {
            if(st.kind().equals("define"))exports.put(st.name().local(),s.definitions.get(st.name().local()));
            if(st.kind().equals("import"))for(String n:st.names())exports.put(n,s.definitions.get(n));
        }
        return new Result(root,exports);
    }
    private Map<String,Binding> imported(Scope s,String raw) {
        if(raw.isEmpty())throw error("AUTHORITY","resolve","empty import path");
        if(resolver==null)throw error("AUTHORITY","resolve","external access denied");
        String path=raw.endsWith(".kivo")?raw:raw+".kivo";Resource resource;
        try {resource=resolver.resolve(s.identity,path,"import");}
        catch(SecurityException e){throw error("AUTHORITY","resolve","resource access denied");}
        catch(IOException e){throw error("IMPORT","resolve","resource unavailable");}
        if(resource==null || resource.identity()==null || resource.identity().isEmpty())throw error("IMPORT","resolve","missing canonical identity");
        String id=resource.identity();
        if(active.contains(id))throw error("CYCLE","resolve","circular import");
        if(cache.containsKey(id)) {
            int h=1+heights.getOrDefault(id,0);
            if(s.depth+h>limits.importDepth())throw error("RESOURCE","resolve","import depth exceeded");
            heights.merge(s.identity,h,Math::max);return cache.get(id);
        }
        if(++imports>limits.importedDocuments())throw error("RESOURCE","resolve","import limit exceeded");
        active.add(id);int count=schemas.size();
        try {
            var result=document(resource.content(),id,s.depth+1);
            cache.put(id,result.exports);heights.merge(s.identity,1+heights.getOrDefault(id,0),Math::max);
            return result.exports;
        } finally {active.remove(id);while(schemas.size()>count)schemas.remove(schemas.size()-1);}
    }
    private void collect(List<Stmt> stmts,Scope s) {
        for(var st:stmts)try {
            switch(st.kind()) {
                case "namespace" -> {
                    String n=st.name().local();
                    if(s.namespaces.containsKey(n))throw error("DUPLICATE","resolve","duplicate namespace");
                    boolean valid;try{valid=new URI(st.path()).isAbsolute() && st.path().chars().allMatch(c->c<128);}catch(Exception e){valid=false;}
                    if(!valid)throw error("NAMESPACE","resolve","namespace must be absolute URI");
                    s.namespaces.put(n,st.path());
                }
                case "define" -> {
                    String n=st.name().local();if(s.definitions.containsKey(n))throw error("DUPLICATE","resolve","duplicate definition");
                    s.definitions.put(n,new Binding(st.expr(),s));
                }
            }
        }catch(KivoException e){throw locate(e,s,st.token());}
        for(var st:stmts)if(st.kind().equals("import"))try {
            var pub=imported(s,st.path());
            if(!st.alias().isEmpty()) {
                if(s.aliases.containsKey(st.alias()))throw error("DUPLICATE","resolve","duplicate import alias");
                s.aliases.put(st.alias(),pub);
            }
            for(String n:st.names()) {
                var b=pub.get(n);if(b==null)throw error("IMPORT","resolve","definition is not public");
                if(s.definitions.containsKey(n))throw error("DUPLICATE","resolve","import name collision");
                s.definitions.put(n,b);
            }
        }catch(KivoException e){throw locate(e,s,st.token());}
    }
    private Value binding(Binding b) {
        if(b==null)throw error("REFERENCE","resolve","missing definition");
        if(b.state==1)throw error("CYCLE","resolve","circular reference");
        if(b.state==2)return b.value;
        b.state=1;b.value=eval(b.expr,b.scope);b.state=2;return b.value;
    }
    private void copied(Value v) {
        walkCharge(v);charge(0,Values.canonical(v,limits).getBytes(StandardCharsets.UTF_8).length);
    }
    private void walkCharge(Value v) {
        charge();v.attributes().values().forEach(this::walkCharge);
        if(v instanceof Obj o)o.properties().values().forEach(this::walkCharge);
        if(v instanceof Arr a)for(var x:a.items())walkCharge(x.value());
    }
    private Value reference(Ref r,Scope s,boolean spread) {
        var alias=r.alias().isEmpty()?null:s.alias(r.alias());
        Value v=binding(r.alias().isEmpty()?s.definition(r.name()):alias==null?null:alias.get(r.name()));
        for(var step:r.steps()) {
            if(step.kind().equals("index")) {
                if(!(v instanceof Arr a) || (long)step.key()>=a.items().size())throw error("REFERENCE","resolve","invalid index");
                v=a.items().get(((Long)step.key()).intValue()).value();
            } else {
                Name n=s.name((Name)step.key());
                var table=step.kind().equals("attribute")?v.attributes():v instanceof Obj o?o.properties():EMPTY;
                v=table.get(n);if(v==null)throw error("REFERENCE","resolve","missing selector");
            }
        }
        if(!spread)copied(v);
        else if(v instanceof Obj o)o.properties().values().forEach(this::copied);
        else if(v instanceof Arr a)for(var x:a.items())copied(x.value());
        return v;
    }
    @SuppressWarnings("unchecked")
    private Value eval(Expr e,Scope s) {
        if(++evaluationDepth>256)throw error("RESOURCE","resolve","evaluation depth exceeded",e.token());
        try {
            charge();
            Value v=switch(e.kind()) {
                case "scalar" -> {
                    var t=(Token)e.data();
                    yield switch(t.kind()) {
                        case "str","multi" -> new Str(t.text(),EMPTY);
                        case "num" -> new Num(Values.number(t.text()),EMPTY);
                        default -> t.text().equals("null")?new Nil(EMPTY):new Bool(t.text().equals("true"),EMPTY);
                    };
                }
                case "ref" -> reference((Ref)e.data(),s,false);
                case "object" -> {
                    var stmts=(List<Stmt>)e.data();var child=new Scope(s,s.identity,s.depth);
                    collect(stmts,child);yield members(stmts,child,false);
                }
                case "array" -> {
                    var items=new ArrayList<Item>();
                    for(var x:(List<Element>)e.data()) {
                        if(x.expr().kind().equals("spread")) {
                            charge();var a=reference((Ref)x.expr().data(),s,true);
                            if(!(a instanceof Arr arr))throw error("REFERENCE","resolve","spread requires array");
                            items.addAll(arr.items());
                        } else items.add(new Item(x.name()==null?null:s.name(x.name()),eval(x.expr(),s)));
                    }
                    yield new Arr(items,EMPTY);
                }
                default -> throw error("REFERENCE","resolve","missing expression");
            };
            if(e.attributes().isEmpty())return v;
            var attrs=new HashMap<>(v.attributes());
            for(var a:e.attributes()) {
                Name n=s.name(a.name());if(attrs.containsKey(n))throw error("DUPLICATE","resolve","duplicate attribute");
                attrs.put(n,eval(a.expr(),s));
            }
            return Value.withAttributes(v,attrs);
        }catch(KivoException ex){throw locate(ex,s,e.token());}
        finally {evaluationDepth--;}
    }
    private Value members(List<Stmt> stmts,Scope s,boolean root) {
        var props=new HashMap<Name,Value>();var attrs=new HashMap<Name,Value>();
        for(var st:stmts)try {
            switch(st.kind()) {
                case "define" -> binding(s.definitions.get(st.name().local()));
                case "schema" -> {
                    if(root)schemas.add(st.expr()!=null?new SchemaAssociation(eval(st.expr(),s),null):new SchemaAssociation(null,st.path()));
                }
                case "root" -> {return eval(st.expr(),s);}
                case "property","attribute","override" -> {
                    Name n=s.name(st.name());var table=st.kind().equals("attribute")?attrs:props;
                    if(table.containsKey(n) && !st.kind().equals("override"))throw error("DUPLICATE","resolve","duplicate name");
                    if(!table.containsKey(n) && st.kind().equals("override"))throw error("REFERENCE","resolve","override target missing");
                    table.put(n,eval(st.expr(),s));
                }
                case "spread" -> {
                    charge();var v=reference(st.ref(),s,true);
                    if(!(v instanceof Obj o))throw error("REFERENCE","resolve","spread requires object");
                    for(var e:o.properties().entrySet()) {
                        if(props.containsKey(e.getKey()))throw error("DUPLICATE","resolve","duplicate spread property");
                        props.put(e.getKey(),e.getValue());
                    }
                }
            }
        }catch(KivoException e){throw locate(e,s,st.token());}
        var bindings=new HashMap<String,String>();
        for(Scope cur=s;cur!=null;cur=cur.parent)cur.namespaces.forEach(bindings::putIfAbsent);
        return new Obj(props,attrs,bindings);
    }
}

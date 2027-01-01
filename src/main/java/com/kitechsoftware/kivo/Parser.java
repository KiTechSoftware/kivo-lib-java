package com.kitechsoftware.kivo;

import java.util.*;
import com.kitechsoftware.kivo.Syntax.Token;
import com.kitechsoftware.kivo.Value.Name;
import static com.kitechsoftware.kivo.KivoException.error;

final class Parser {
    record Ref(String alias,String name,List<Step> steps) {}
    record Step(String kind,Object key) {}
    record Attr(Name name,Expr expr) {}
    record Expr(String kind,Object data,Token token,List<Attr> attributes) {
        Expr with(List<Attr> a) {var all=new ArrayList<>(a);all.addAll(attributes);return new Expr(kind,data,token,all);}
    }
    record Element(Name name,Expr expr) {}
    record Stmt(String kind,Token token,Name name,Expr expr,Ref ref,String path,String alias,List<String> names,boolean exported) {
        Stmt(String k,Token t,Name n,Expr e) {this(k,t,n,e,null,"","",List.of(),false);}
        Stmt(String k,Token t) {this(k,t,null,null);}
    }
    private final List<Token> ts; private final Limits limits;
    private int i,depth;
    Parser(List<Token> tokens,Limits limits) {ts=tokens.stream().filter(t->!t.kind().equals("comment")).toList();this.limits=limits;}
    Token peek() {return peek(0);}
    Token peek(int n) {return ts.get(Math.min(i+n,ts.size()-1));}
    Token take() {var t=peek();if(!t.kind().equals("eof"))i++;return t;}
    boolean is(String k) {return peek().kind().equals(k);}
    boolean word(String w,int n) {return peek(n).kind().equals("id") && peek(n).text().equals(w);}
    boolean accept(String k) {if(is(k)){take();return true;}return false;}
    void need(String k) {if(!accept(k))throw error("SYNTAX","parse","expected "+k,peek());}
    void enter() {if(++depth>limits.nesting())throw error("RESOURCE","parse","nesting limit exceeded",peek());}
    void lines() {while(accept("nl")){}}
    void boundary(Set<String> punctuation) {
        boolean found=false;
        while(accept("nl"))found=true;
        if(punctuation.contains(peek().kind())) {take();lines();found=true;}
        if(!found)throw error("SYNTAX","parse","expected separator",peek());
    }
    Name name() {
        var t=take();
        if(!Set.of("id","str").contains(t.kind()))throw error("SYNTAX","parse","expected name",t);
        if(t.kind().equals("id") && accept(":")) {
            var u=take();if(!Set.of("id","str").contains(u.kind()))throw error("SYNTAX","parse","expected qualified name",u);
            return new Name(t.text(),u.text());
        }
        return new Name(t.text());
    }
    Ref reference(Token start) {
        var t=take();if(!t.kind().equals("id") || t.span().start()!=start.span().end())
            throw error("SYNTAX","parse","reference must be contiguous",t);
        String alias="",n=t.text();int end=t.span().end();var steps=new ArrayList<Step>();
        if(is(":") && peek().span().start()==end) {
            take();var u=take();if(!u.kind().equals("id") || u.span().start()!=end+1)
                throw error("SYNTAX","parse","invalid imported reference",u);
            alias=n;n=u.text();end=u.span().end();
        }
        while(peek().span().start()==end && Set.of(".","[").contains(peek().kind())) {
            var p=take();
            if(p.kind().equals(".")) {
                boolean attr=accept("@");var u=take();
                if(!u.kind().equals("id"))throw error("SYNTAX","parse","invalid selector",u);
                Name key=new Name(u.text());end=u.span().end();
                if(is(":") && peek().span().start()==end) {
                    take();var v=take();if(!Set.of("id","str").contains(v.kind()) || v.span().start()!=end+1)
                        throw error("SYNTAX","parse","invalid selector",v);
                    key=new Name(u.text(),v.text());end=v.span().end();
                }
                steps.add(new Step(attr?"attribute":"property",key));
            } else {
                boolean attr=accept("@");var u=take();
                if(u.span().start()!=p.span().end()+(attr?1:0))throw error("SYNTAX","parse","selector must be contiguous",u);
                if(u.kind().equals("str"))steps.add(new Step(attr?"attribute":"property",new Name(u.text())));
                else if(!attr && u.kind().equals("num") && u.raw().matches("0|[1-9][0-9]{0,18}")) {
                    long index;try{index=Long.parseLong(u.raw());}catch(NumberFormatException e){index=Long.MAX_VALUE;}
                    steps.add(new Step("index",index));
                } else throw error("SYNTAX","parse","invalid selector",u);
                var close=take();if(!close.kind().equals("]") || close.span().start()!=u.span().end())
                    throw error("SYNTAX","parse","invalid selector closing",close);
                end=close.span().end();
            }
        }
        return new Ref(alias,n,steps);
    }
    List<Attr> attrs() {
        need("(");enter();
        try {
            lines();var out=new ArrayList<Attr>();
            while(!is(")")) {
                need("@");var n=name();var nested=is("(")?attrs():List.<Attr>of();need("=");
                var v=value().with(nested);out.add(new Attr(n,v));
                if(!is(")"))boundary(Set.of(","));
            }
            if(out.isEmpty())throw error("SYNTAX","parse","empty attributes",peek());
            take();return out;
        } finally {depth--;}
    }
    boolean namedAhead() {
        int n=0;if(!Set.of("id","str").contains(peek(n++).kind()))return false;
        if(peek(n).kind().equals(":")) {n++;if(!Set.of("id","str").contains(peek(n++).kind()))return false;}
        if(peek(n).kind().equals("(")) {
            int d=0;do {String k=peek(n++).kind();if(k.equals("eof"))return false;
                if(k.equals("("))d++;else if(k.equals(")"))d--;
            } while(d!=0);
        }
        return Set.of("=",":=","{").contains(peek(n).kind());
    }
    boolean selective() {
        if(!peek(1).kind().equals("{"))return false;
        int n=1,d=0;while(!peek(n).kind().equals("eof")) {
            String k=peek(n++).kind();if(k.equals("{"))d++;else if(k.equals("}"))d--;
            if(d==0)return word("from",n);
        }
        return false;
    }
    Expr value() {
        var a=is("(")?attrs():List.<Attr>of();var t=peek();
        if(accept("{")) {
            enter();try {var stmts=statements("}",false);need("}");return new Expr("object",stmts,t,a);}finally{depth--;}
        }
        if(accept("[")) {
            enter();try {
                lines();var items=new ArrayList<Element>();
                while(!is("]")) {
                    if(is("...")) {var p=take();items.add(new Element(null,new Expr("spread",reference(p),p,List.of())));}
                    else if(namedAhead()) {
                        var n=name();var attrs=is("(")?attrs():List.<Attr>of();if(is(":="))throw error("SYNTAX","parse","override requires an object member",peek());accept("=");
                        items.add(new Element(n,value().with(attrs)));
                    } else items.add(new Element(null,value()));
                    if(!is("]"))boundary(Set.of(","));
                }
                take();return new Expr("array",items,t,a);
            } finally {depth--;}
        }
        if(accept("$"))return new Expr("ref",reference(t),t,a);
        if(Set.of("str","multi","num").contains(t.kind()) || t.kind().equals("id") && Set.of("true","false","null").contains(t.text())) {
            take();return new Expr("scalar",t,t,a);
        }
        throw error("SYNTAX","parse","expected value",t);
    }
    List<Stmt> statements() {return statements("eof",true);}
    List<Stmt> statements(String end,boolean root) {
        var out=new ArrayList<Stmt>();lines();
        while(!is(end)) {
            var first=peek();boolean pub=false;
            if(word("pub",0) && root && (word("define",1) || word("import",1))) {
                take();pub=true;if(word("import",0) && !selective())
                    throw error("SYNTAX","parse","only selective imports may be re-exported",first);
            }
            var t=peek();Stmt st;
            if(t.kind().equals("eof"))throw error("SYNTAX","parse","unexpected end",t);
            else if(word("define",0) && peek(1).kind().equals("id")) {
                take();var n=new Name(take().text());if(!accept("=") && !is("{"))throw error("SYNTAX","parse","expected definition value",peek());
                st=new Stmt("define",t,n,value(),null,"","",List.of(),pub);
            } else if(word("namespace",0) && peek(1).kind().equals("id")) {
                take();var n=new Name(take().text());need("=");var uri=take();
                if(!uri.kind().equals("str"))throw error("SYNTAX","parse","expected URI string",uri);
                st=new Stmt("namespace",t,n,null,null,uri.text(),"",List.of(),false);
            } else if(word("import",0) && (peek(1).kind().equals("str") || selective())) {
                take();var names=new ArrayList<String>();String alias="";
                if(accept("{")) {
                    do {var u=take();if(!u.kind().equals("id"))throw error("SYNTAX","parse","expected imported name",u);names.add(u.text());}while(accept(","));
                    need("}");if(!word("from",0))throw error("SYNTAX","parse","expected from",peek());take();
                }
                var path=take();if(!path.kind().equals("str"))throw error("SYNTAX","parse","expected import path",path);
                if(names.isEmpty()) {
                    if(!word("as",0))throw error("SYNTAX","parse","expected import alias",peek());take();
                    var a=take();if(!a.kind().equals("id"))throw error("SYNTAX","parse","expected alias",a);alias=a.text();
                }
                st=new Stmt("import",t,null,null,null,path.text(),alias,names,pub);
            } else if(root && word("schema",0) && Set.of("{","str").contains(peek(1).kind())) {
                take();st=is("str")?new Stmt("schema",t,null,null,null,take().text(),"",List.of(),false):new Stmt("schema",t,null,value());
            } else if(accept("..."))st=new Stmt("spread",t,null,null,reference(t),"","",List.of(),false);
            else if(!root && accept("@")) {
                var n=name();var a=is("(")?attrs():List.<Attr>of();need("=");st=new Stmt("attribute",t,n,value().with(a));
            } else if(word("override",0) && Set.of("id","str").contains(peek(1).kind())) {
                take();var n=name();need("=");st=new Stmt("override",t,n,value());
            } else if(namedAhead()) {
                var n=name();var a=is("(")?attrs():List.<Attr>of();boolean override=is(":=");if(override && !a.isEmpty())throw error("SYNTAX","parse","override cannot have header attributes",peek());if(override)take();else accept("=");
                st=new Stmt(override?"override":"property",t,n,value().with(a));
            } else if(root && out.stream().noneMatch(x->Set.of("property","spread","override").contains(x.kind())))
                st=new Stmt("root",t,null,value());
            else throw error("SYNTAX","parse","expected declaration",t);
            out.add(st);
            if(st.kind().equals("root")) {lines();if(!is(end))throw error("SYNTAX","parse","unexpected root content",peek());break;}
            if(!is(end))boundary(root?Set.of(";"):Set.of(",",";"));
        }
        return out;
    }
}

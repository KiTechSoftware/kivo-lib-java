package com.kitechsoftware.kivo;

import java.nio.charset.StandardCharsets;
import java.util.*;
import com.kitechsoftware.kivo.Syntax.Token;
import com.kitechsoftware.kivo.Kivo.FormatMode;
import static com.kitechsoftware.kivo.KivoException.error;

final class Formatting {
    static boolean open(String k){return Set.of("{","[","(").contains(k);}
    static boolean close(String k){return Set.of("}","]",")").contains(k);}
    static boolean lineComment(Token t){return t.kind().equals("comment") && (t.raw().startsWith("//") || t.raw().startsWith("#"));}
    static String format(String source,FormatMode mode,Limits limits) {
        var ts=Syntax.scan(source,limits);new Parser(ts,limits).statements();
        var f=new Formatting();return f.run(source,mode,limits,ts);
    }
    private final StringBuilder out=new StringBuilder();private byte[] bytes;private List<Token> ts;private FormatMode mode;
    void newline(int d,int n){out.append("\n".repeat(n)).append("    ".repeat(Math.max(0,d)));}
    int lines(int a,int b){int n=0;for(int i=a;i<b;i++)if(bytes[i]==10)n++;return n;}
    void comments(int start,int end,int first,int last,int depth,boolean force) {
        int cursor=start;boolean wrote=false;
        for(var c:ts.subList(first,last)) {
            if(!c.kind().equals("comment"))continue;
            int n=lines(cursor,c.span().start());
            if(n>0) {if(cursor!=start || !out.isEmpty())newline(depth,n);}
            else if(!out.isEmpty() && (c.span().start()>cursor || mode!=FormatMode.COMPACT))out.append(' ');
            out.append(c.raw());cursor=c.span().end();wrote=true;
        }
        if(!wrote)return;
        int n=lines(cursor,end);
        if(n>0 || force)newline(depth,n>0?n:1);else if(end<bytes.length)out.append(' ');
    }
    String run(String source,FormatMode mode,Limits limits,List<Token> ts) {
        this.bytes=source.getBytes(StandardCharsets.UTF_8);this.ts=ts;this.mode=mode;
        var sig=new ArrayList<Integer>();
        for(int i=0;i<ts.size();i++)if(!Set.of("nl","eof","comment",",",";").contains(ts.get(i).kind()))sig.add(i);
        var selector=new HashSet<Integer>();boolean path=false;
        for(int j=0;j<sig.size();j++) {
            var t=ts.get(sig.get(j));
            if(j>0 && ts.get(sig.get(j-1)).span().end()!=t.span().start())path=false;
            if(Set.of("$","...").contains(t.kind())){path=true;continue;}
            if(path) {
                if(t.kind().equals("["))selector.add(j);
                else if(!Set.of("]",".","@",":","id","str","num").contains(t.kind()))path=false;
            }
        }
        var multi=new HashMap<Integer,Boolean>();var opens=new ArrayDeque<Integer>();
        for(int j=0;j<sig.size();j++) {
            var t=ts.get(sig.get(j));
            if(open(t.kind()))opens.push(j);
            else if(close(t.kind()) && !opens.isEmpty()) {
                int k=opens.pop();boolean m=false;
                if(!selector.contains(k)) {
                    m=mode==FormatMode.STANDARD;
                    if(mode==FormatMode.INLINE)for(var x:ts.subList(sig.get(k)+1,sig.get(j)))
                        if(x.kind().equals("multi") || lineComment(x) || x.kind().equals("comment") && x.raw().contains("\n"))m=true;
                }
                multi.put(k,m);
            }
        }
        var stack=new ArrayList<Boolean>();
        if(sig.isEmpty())comments(0,bytes.length,0,ts.size(),0,false);
        else {
            comments(0,ts.get(sig.getFirst()).span().start(),0,sig.getFirst(),0,false);
            for(int j=0;j<sig.size();j++) {
                int index=sig.get(j);var t=ts.get(index);
                if(j>0) {
                    int pi=sig.get(j-1);var p=ts.get(pi);var gap=ts.subList(pi+1,index);
                    boolean boundary=gap.stream().anyMatch(x->Set.of("nl",",",";").contains(x.kind()));
                    boolean comment=gap.stream().anyMatch(x->x.kind().equals("comment"));
                    int depth=stack.size()-(close(t.kind()) && !stack.isEmpty()?1:0);
                    boolean m=!stack.isEmpty() && stack.getLast(),items=!open(p.kind()) && !close(t.kind());
                    if(comment) {
                        if(boundary && items) {
                            if(!stack.isEmpty())out.append(',');
                            else if(mode==FormatMode.COMPACT && gap.stream().noneMatch(Formatting::lineComment))out.append(';');
                        }
                        boolean force=m && (open(p.kind()) || close(t.kind()) || boundary) ||
                            stack.isEmpty() && boundary && mode!=FormatMode.COMPACT;
                        comments(p.span().end(),t.span().start(),pi+1,index,depth,force);
                    } else if(close(t.kind())) {if(!open(p.kind()) && m)newline(depth,1);}
                    else if(open(p.kind())) {if(m)newline(depth,1);}
                    else if(boundary) {
                        if(depth==0) {if(mode==FormatMode.COMPACT)out.append(';');else newline(0,1);}
                        else if(m){out.append(',');newline(depth,1);}
                        else {out.append(',');if(mode!=FormatMode.COMPACT)out.append(' ');}
                    } else {
                        boolean space;
                        if(t.kind().equals("[") && selector.contains(j))space=false;
                        else if(Set.of("=",":=","(","{","[").contains(t.kind()) || Set.of("=",":=").contains(p.kind()))space=mode!=FormatMode.COMPACT;
                        else if(Set.of(":",".").contains(t.kind()) || Set.of(":",".","@","$","...").contains(p.kind()))space=false;
                        else space=true;
                        if(space)out.append(' ');
                    }
                }
                if(close(t.kind()) && !stack.isEmpty())stack.removeLast();
                out.append(t.raw());if(open(t.kind()))stack.add(multi.getOrDefault(j,false));
            }
            int i=sig.getLast();comments(ts.get(i).span().end(),bytes.length,i+1,ts.size(),0,false);
        }
        if(!out.toString().endsWith("\n"))out.append('\n');
        String result=out.toString();
        if(result.getBytes(StandardCharsets.UTF_8).length>limits.expansionBytes())throw error("RESOURCE","format","output budget exceeded");
        return result;
    }
}

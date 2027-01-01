package com.kitechsoftware.kivo;

import com.fasterxml.jackson.databind.*;
import com.google.re2j.Pattern;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.kitechsoftware.kivo.KivoException.error;

final class Syntax {
    record Token(String kind, String raw, String text, KivoException.Span span) {}
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:0[xX][0-9a-fA-F](?:_?[0-9a-fA-F])*|0[bB][01](?:_?[01])*|0[oO][0-7](?:_?[0-7])*|(?:0|[1-9](?:_?[0-9])*)(?:\\.[0-9](?:_?[0-9])*)?(?:[eE][+-]?[0-9](?:_?[0-9])*)?)");
    private static final Map<String,int[][]> RANGES = ranges();
    private static Map<String,int[][]> ranges() {
        try (var in=Syntax.class.getResourceAsStream("/xid-ranges.json")) {
            JsonNode root=new ObjectMapper().readTree(Objects.requireNonNull(in));
            var map=new HashMap<String,int[][]>();
            for (String key:List.of("XID_Start","XID_Continue")) {
                var a=root.get(key); var ranges=new int[a.size()][2];
                for(int i=0;i<a.size();i++) { ranges[i][0]=a.get(i).get(0).intValue(); ranges[i][1]=a.get(i).get(1).intValue(); }
                map.put(key,ranges);
            }
            return map;
        } catch(IOException e) { throw new ExceptionInInitializerError(e); }
    }
    private static boolean in(String key,int cp) {
        var a=RANGES.get(key); int lo=0,hi=a.length;
        while(lo<hi) { int m=(lo+hi)>>>1; if(a[m][1]<cp)lo=m+1;else hi=m; }
        return lo<a.length && a[lo][0]<=cp;
    }
    static boolean start(int cp) { return cp=='_' || in("XID_Start",cp); }
    static boolean continuation(int cp) { return cp=='_' || cp=='-' || in("XID_Continue",cp); }
    static boolean name(String s) {
        int[] cp=s.codePoints().toArray();
        if(cp.length==0 || !start(cp[0]))return false;
        for(int i=1;i<cp.length;i++)if(!continuation(cp[i]))return false;
        return true;
    }
    static List<Token> scan(String s,Limits l) { return new Lexer(s,l).scan(); }
    private static final class Lexer {
        final String s; final Limits l; final int[] offsets; final List<Token> out=new ArrayList<>();
        int i,count;
        Lexer(String s,Limits l) {
            this.s=s;this.l=l;
            if(s.getBytes(StandardCharsets.UTF_8).length>l.sourceBytes())throw error("RESOURCE","lex","source limit exceeded");
            offsets=new int[s.length()+1]; int p=0,b=0;
            while(p<s.length()) {
                int cp=s.codePointAt(p),w=Character.charCount(cp);
                if(cp>=0xd800 && cp<=0xdfff)throw error("SYNTAX","lex","invalid Unicode scalar");
                offsets[p]=b; if(w==2)offsets[p+1]=b;
                b+=cp<128?1:cp<2048?2:cp<65536?3:4; p+=w;offsets[p]=b;
            }
        }
        Token token(String k,int a,int b,String text) { return new Token(k,s.substring(a,b),text,new KivoException.Span(offsets[a],offsets[b])); }
        void add(String k,int a,int b,String text) {
            var t=token(k,a,b,text);
            if(!Set.of("nl","comment","eof").contains(k) && ++count>l.tokens())throw error("RESOURCE","lex","token limit exceeded",t);
            out.add(t);
        }
        void add(String k,int a,int b) { add(k,a,b,s.substring(a,b)); }
        void bad(int a,int b,String msg) { throw error("SYNTAX","lex",msg,token("",a,b,"")); }
        int hex(int a) {
            if(i+4>s.length()) {bad(a,i,"invalid Unicode escape");return 0;}
            int n=0;
            for(int j=0;j<4;j++) {int d=Character.digit(s.charAt(i++),16);if(d<0)bad(a,i,"invalid Unicode escape");n=n*16+d;}
            return n;
        }
        void string(int a,char c) {
            String delimiter=String.valueOf(c); if(s.startsWith(delimiter.repeat(3),i))delimiter=delimiter.repeat(3);
            i+=delimiter.length();var value=new StringBuilder();
            while(i<s.length() && !s.startsWith(delimiter,i)) {
                char x=s.charAt(i++);
                if(delimiter.length()==1 && x<32)bad(i-1,i,"control in string");
                if(c=='"' && x=='\\') {
                    if(i==s.length())bad(a,i,"unclosed string");
                    char e=s.charAt(i++);
                    switch(e) {
                        case '"','\\','/' -> value.append(e);
                        case 'b' -> value.append('\b'); case 'f' -> value.append('\f');
                        case 'n' -> value.append('\n'); case 'r' -> value.append('\r'); case 't' -> value.append('\t');
                        case 'u' -> {
                            int n=hex(a);
                            if(n>=0xd800 && n<=0xdbff) {
                                if(!s.startsWith("\\u",i))bad(a,i,"unpaired surrogate");
                                i+=2;int m=hex(a);if(m<0xdc00 || m>0xdfff)bad(a,i,"unpaired surrogate");
                                value.append((char)n).append((char)m);
                            } else {if(n>=0xdc00 && n<=0xdfff)bad(a,i,"unpaired surrogate");value.append((char)n);}
                        }
                        default -> bad(i-2,i,"invalid escape");
                    }
                } else value.append(x);
            }
            if(i==s.length())bad(a,i,"unclosed string");
            i+=delimiter.length();add(delimiter.length()==3?"multi":"str",a,i,value.toString());
        }
        List<Token> scan() {
            i=s.startsWith("\uFEFF")?1:0;
            while(i<s.length()) {
                int a=i;char c=s.charAt(i);
                if(c==' ' || c=='\t')i++;
                else if(c=='\n' || s.startsWith("\r\n",i)) {i+=c=='\r'?2:1;add("nl",a,i);}
                else if(c=='#' || s.startsWith("//",i)) {while(i<s.length() && s.charAt(i)!='\r' && s.charAt(i)!='\n')i++;add("comment",a,i);}
                else if(s.startsWith("/*",i)) {
                    i+=2;int depth=1;
                    while(i<s.length() && depth>0) {
                        if(s.startsWith("/*",i)) {i+=2;if(++depth>l.commentDepth())throw error("RESOURCE","lex","comment depth exceeded");}
                        else if(s.startsWith("*/",i)) {i+=2;depth--;} else i++;
                    }
                    if(depth!=0)bad(a,i,"unclosed comment");add("comment",a,i);
                } else if(c=='"' || c=='\'')string(a,c);
                else if(s.startsWith(":=",i)) {i+=2;add(":=",a,i);}
                else if(s.startsWith("...",i)) {i+=3;add("...",a,i);}
                else if("{}[]()=,;@$:.".indexOf(c)>=0) {i++;add(String.valueOf(c),a,i);}
                else if(start(s.codePointAt(i))) {
                    i+=Character.charCount(s.codePointAt(i));
                    while(i<s.length() && continuation(s.codePointAt(i)))i+=Character.charCount(s.codePointAt(i));
                    add("id",a,i);
                } else if(c>='0' && c<='9' || c=='+' || c=='-') {
                    i++;while(i<s.length() && "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.+-".indexOf(s.charAt(i))>=0)i++;
                    String raw=s.substring(a,i);
                    if(!NUMBER.matcher(raw).matches())bad(a,i,"invalid number");
                    String clean=raw.replace("_","").replaceFirst("^[+-]","").toLowerCase(Locale.ROOT);
                    boolean radix=clean.startsWith("0x") || clean.startsWith("0o") || clean.startsWith("0b");
                    long digits=radix?clean.length()-2:clean.chars().filter(x->x>='0' && x<='9').count();
                    String exp=!radix && clean.contains("e")?clean.substring(clean.indexOf('e')+1).replaceFirst("^[+-]?0*",""):"";
                    if(exp.length()>5 || !exp.isEmpty() && Integer.parseInt(exp)>l.decimalExponent())throw error("RESOURCE","lex","decimal exponent limit exceeded",token("num",a,i,raw));
                    if(digits>l.numericDigits())throw error("RESOURCE","lex","numeric digit limit exceeded",token("num",a,i,raw));
                    add("num",a,i);
                } else bad(i,i+Character.charCount(s.codePointAt(i)),"unexpected character");
            }
            add("eof",i,i,"");return out;
        }
    }
}

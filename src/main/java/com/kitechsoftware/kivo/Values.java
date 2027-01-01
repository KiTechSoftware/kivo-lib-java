package com.kitechsoftware.kivo;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.kitechsoftware.kivo.Value.*;
import static com.kitechsoftware.kivo.KivoException.error;

final class Values {
    private static final ObjectMapper JSON=new ObjectMapper();
    static String number(String raw) {
        String s=raw.replace("_","").toLowerCase(Locale.ROOT);
        if(s.startsWith("+"))s=s.substring(1);
        boolean negative=s.startsWith("-");if(negative)s=s.substring(1);
        String digits;int power;
        if(s.startsWith("0x") || s.startsWith("0o") || s.startsWith("0b")) {
            int radix=s.charAt(1)=='x'?16:s.charAt(1)=='o'?8:2;
            digits=new BigInteger(s.substring(2),radix).toString();power=0;
        } else {
            int e=s.indexOf('e');String mant=e<0?s:s.substring(0,e),exp=e<0?"0":s.substring(e+1);
            int dot=mant.indexOf('.');int fraction=dot<0?0:mant.length()-dot-1;
            digits=mant.replace(".","");
            boolean neg=exp.startsWith("-");exp=exp.replaceFirst("^[+-]?0*","");
            int exponent=exp.isEmpty()?0:Integer.parseInt(exp);
            power=(neg?-exponent:exponent)-fraction;
        }
        digits=digits.replaceFirst("^0+","");if(digits.isEmpty())return "0";
        String trimmed=digits.replaceFirst("0+$","");power+=digits.length()-trimmed.length();digits=trimmed;
        String sign=negative?"-":"";
        if(count(digits,power)<=4096)return sign+plain(digits,power);
        int[][] intervals={{-10000,-10000},{-9999,-1000},{-999,-100},{-99,-10},{-9,-1},{0,0},{1,9},{10,99},{100,999},{1000,9999},{10000,10000}};
        Integer best=null;int bestCost=Integer.MAX_VALUE;
        for(var r:intervals)for(int x:new int[]{power,power+digits.length()-1,0}) {
            int e=Math.max(r[0],Math.min(r[1],x)),cost=count(digits,power-e)+String.valueOf(Math.abs(e)).length();
            if(cost<=4096 && (cost<bestCost || cost==bestCost && (Math.abs(e)<Math.abs(best) || Math.abs(e)==Math.abs(best) && e<best))) {
                best=e;bestCost=cost;
            }
        }
        if(best!=null)return sign+plain(digits,power-best)+"e"+best;
        if(power>=0) {
            String hex=new BigInteger(digits).multiply(BigInteger.TEN.pow(power)).toString(16);
            if(hex.length()<=4096)return sign+"0x"+hex;
        }
        throw error("RESOURCE","lex","number outside canonical profile");
    }
    private static int count(String d,int p) {return p>=0?d.length()+p:d.length()+p>0?d.length():1-p;}
    private static String plain(String d,int p) {
        if(p>=0)return d+"0".repeat(p);
        int split=d.length()+p;
        return split>0?d.substring(0,split)+"."+d.substring(split):"0."+"0".repeat(-split)+d;
    }
    static String quote(String s) {
        var b=new StringBuilder("\"");
        for(char c:s.toCharArray())switch(c) {
            case '"' -> b.append("\\\"");case '\\' -> b.append("\\\\");case '\b' -> b.append("\\b");
            case '\f' -> b.append("\\f");case '\n' -> b.append("\\n");case '\r' -> b.append("\\r");case '\t' -> b.append("\\t");
            default -> {if(c<32)b.append(String.format(Locale.ROOT,"\\u%04x",(int)c));else b.append(c);}
        }
        return b.append('"').toString();
    }
    private static Map<String,String> namespaces(Value root) {
        var found=new TreeSet<String>(Name::compareUnicode);walk(root,found);
        var out=new LinkedHashMap<String,String>();int i=0;for(String uri:found)out.put(uri,"ns"+(++i));return out;
    }
    private static void entry(Name n,Value x,Set<String> found) {
        if(!n.namespace().isEmpty())found.add(n.namespace());walk(x,found);
    }
    private static void walk(Value v,Set<String> found) {
        v.attributes().forEach((n,x)->entry(n,x,found));
        if(v instanceof Obj o)o.properties().forEach((n,x)->entry(n,x,found));
        if(v instanceof Arr a)for(var x:a.items()) {if(x.name()!=null)entry(x.name(),x.value(),found);else walk(x.value(),found);}
    }
    static ObjectNode envelope(Value root) {
        var ns=namespaces(root);var out=JSON.createObjectNode();var n=out.putObject("@namespaces");
        ns.forEach((uri,prefix)->n.put(prefix,uri));out.set("@value",node(root,ns));return out;
    }
    private static ObjectNode name(Name n,Map<String,String> ns) {
        var out=JSON.createObjectNode().put("local",n.local());
        if(!n.namespace().isEmpty())out.put("namespace",ns.get(n.namespace()));return out;
    }
    private static ObjectNode node(Value v,Map<String,String> ns) {
        var out=JSON.createObjectNode();
        switch(v) {
            case Obj o -> {
                out.put("@type","object");var a=out.putArray("@value");
                new TreeMap<>(o.properties()).forEach((n,x)->{var row=a.addObject();row.set("@name",name(n,ns));row.set("@value",node(x,ns));});
            }
            case Arr x -> {
                out.put("@type","array");var a=out.putArray("@value");
                for(var item:x.items()) {
                    if(item.name()==null)a.add(node(item.value(),ns));
                    else {var row=a.addObject();row.set("@name",name(item.name(),ns));row.set("@value",node(item.value(),ns));}
                }
            }
            case Str x -> {out.put("@type","string");out.put("@value",x.value());}
            case Num x -> {out.put("@type","number");out.put("@value",x.value());}
            case Bool x -> {out.put("@type","boolean");out.put("@value",x.value());}
            case Nil x -> out.put("@type","null");
        }
        if(!v.attributes().isEmpty()) {
            var a=out.putArray("@attributes");
            new TreeMap<>(v.attributes()).forEach((n,x)->{var row=a.addObject();row.set("@name",name(n,ns));row.set("@value",node(x,ns));});
        }
        return out;
    }
    static String canonical(Value root,Limits limits) {
        var writer=new Writer(namespaces(root),limits);var out=new StringBuilder();
        writer.ns.forEach((uri,p)->out.append("namespace ").append(p).append(" = ").append(quote(uri)).append('\n'));
        if(root instanceof Obj o && o.attributes().isEmpty() && !o.properties().isEmpty()) {
            new TreeMap<>(o.properties()).forEach((n,v)->out.append(writer.named(n,v,0,true)).append('\n'));
        } else out.append(writer.value(root,0,false)).append('\n');
        String result=out.toString();
        if(result.getBytes(StandardCharsets.UTF_8).length>limits.expansionBytes())throw error("RESOURCE","format","output budget exceeded");
        return result;
    }
    private record Writer(Map<String,String> ns,Limits limits) {
        String indent(int d) {return "    ".repeat(d);}
        String name(Name n) {
            String local=Syntax.name(n.local())?n.local():quote(n.local());
            return (n.namespace().isEmpty()?"":ns.get(n.namespace())+":")+local;
        }
        String attrs(Value v,int d) {
            if(v.attributes().isEmpty())return "";
            var rows=new ArrayList<String>();
            new TreeMap<>(v.attributes()).forEach((n,x)->rows.add(indent(d+1)+"@"+name(n)+
                (x.attributes().isEmpty()?"":" "+attrs(x,d+1))+" = "+value(x,d+1,true)));
            return "(\n"+String.join(",\n",rows)+"\n"+indent(d)+")";
        }
        String named(Name n,Value v,int d,boolean top) {
            String prefix=name(n)+(v.attributes().isEmpty()?"":" "+attrs(v,d));
            return prefix+(v instanceof Obj && !(top && n.equals(new Name("schema")))?" ":" = ")+value(v,d,true);
        }
        String value(Value v,int d,boolean omit) {
            if(d>limits.nesting())throw error("RESOURCE","format","output nesting exceeded");
            String prefix=!omit && !v.attributes().isEmpty()?attrs(v,d)+" ":"";
            String body=switch(v) {
                case Obj o -> {
                    var rows=new ArrayList<String>();
                    new TreeMap<>(o.properties()).forEach((n,x)->rows.add(indent(d+1)+named(n,x,d+1,false)));
                    yield rows.isEmpty()?"{}":"{\n"+String.join(",\n",rows)+"\n"+indent(d)+"}";
                }
                case Arr a -> {
                    var rows=new ArrayList<String>();
                    for(var x:a.items())rows.add(indent(d+1)+(x.name()==null?value(x.value(),d+1,false):named(x.name(),x.value(),d+1,false)));
                    yield rows.isEmpty()?"[]":"[\n"+String.join(",\n",rows)+"\n"+indent(d)+"]";
                }
                case Str x -> quote(x.value());case Num x -> x.value();case Bool x -> String.valueOf(x.value());case Nil x -> "null";
            };
            return prefix+body;
        }
    }
}

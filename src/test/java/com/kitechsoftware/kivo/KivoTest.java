package com.kitechsoftware.kivo;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import com.kitechsoftware.kivo.Value.*;
import com.kitechsoftware.kivo.Kivo.*;
import com.fasterxml.jackson.databind.ObjectMapper;

class KivoTest {
    @Test void readAndCanonicalize() {
        var d=Kivo.read("server { port = 0x1f90, enabled = true }");
        var server=(Obj)((Obj)d.root()).get("server");
        assertEquals("8080",((Num)server.get("port")).value());
        assertEquals(Kivo.envelope(d.root()),Kivo.envelope(Kivo.read(Kivo.canonical(d.root())).root()));
    }
    @Test void definitionsAndOverrides() {
        var d=Kivo.read("define base { a = 1 }\n...base\na := 2\ncopy = $base.a");
        var root=(Obj)d.root();
        assertEquals("2",((Num)root.get("a")).value());
        assertEquals("1",((Num)root.get("copy")).value());
    }
    @Test void colonOverrides() {
        var root=(Obj)Kivo.read("x = 1\nx := (@tag = true) 2").root();
        assertEquals("2",((Num)root.get("x")).value());
        assertThrows(KivoException.class,()->Kivo.read("x := 2"));
        assertThrows(KivoException.class,()->Kivo.read("a = [x := 2]"));
        assertThrows(KivoException.class,()->Kivo.read("x = 1\nx (@tag = true) := 2"));
    }
    @Test void attributesAndNamespaces() {
        var d=Kivo.read("namespace n = \"urn:example\"\nn:service (@tag = \"prod\") { ports = [80, 443] }");
        var service=(Obj)((Obj)d.root()).properties().get(new Name("urn:example","service"));
        assertEquals("prod",((Str)service.attributes().get(new Name("tag"))).value());
        assertEquals(Kivo.envelope(d.root()),Kivo.envelope(Kivo.read(Kivo.canonical(d.root())).root()));
    }
    @Test void importsRequireAuthority() {
        String source="import { host } from \"config\"\nvalue = $host";
        var err=assertThrows(KivoException.class,()->Kivo.read(source));
        assertEquals("KIVO_AUTHORITY",err.code());
        Resolver resolver=(from,path,kind)->{
            assertEquals("config.kivo",path);return new Resource(path,"pub define host = \"localhost\"");
        };
        var d=Kivo.read(source,new Limits(),resolver,"<input>","1.0");
        assertEquals("localhost",((Str)((Obj)d.root()).get("value")).value());
    }
    @Test void errorsAndLimits() {
        assertEquals("KIVO_CYCLE",assertThrows(KivoException.class,()->Kivo.read("define x = $x\na = $x")).code());
        assertEquals("KIVO_SYNTAX",assertThrows(KivoException.class,()->Kivo.read("a = [")).code());
        var l=new Limits(1<<20,128,2,100000,8<<20,4096,10000,64,256,32,8<<20,800000,4096,1000,1000000,100000);
        assertEquals("KIVO_RESOURCE",assertThrows(KivoException.class,()->Kivo.read("a = 1",l,null,"<input>","1.0")).code());
    }
    @Test void nativeSchema() {
        var d=Kivo.read("schema { properties { port { type = \"integer\"; required = true } } }\nport = \"bad\"");
        var errors=Kivo.validate(d);
        assertEquals(1,errors.size());assertEquals("type",errors.getFirst().constraint());
    }
    @Test void formatting() {
        String source="# comment\nserver { port=8080, enabled=true }";
        String formatted=Kivo.format(source,FormatMode.STANDARD);
        assertTrue(formatted.contains("# comment"));
        assertEquals(Kivo.envelope(Kivo.read(source).root()),Kivo.envelope(Kivo.read(formatted).root()));
        assertEquals("port=8080\n",Kivo.format("port = 8080",FormatMode.COMPACT));
    }
    @Test void jsonSchema() throws Exception {
        var schema=new ObjectMapper().readTree("{\"type\":\"object\",\"properties\":{\"port\":{\"type\":\"integer\",\"minimum\":9000}}}");
        var errors=Kivo.validateJson(Kivo.read("port = 8080"),schema,"json-compatible",new Limits(),null,"inline.json");
        assertEquals(1,errors.size());assertEquals("minimum",errors.getFirst().constraint());
        assertEquals("KIVO_REPRESENTATION",assertThrows(KivoException.class,()->Kivo.validateJson(
            Kivo.read("port = 8080"),schema,"",new Limits(),null,"inline.json")).code());
    }
    @Test void deniesExternalJsonReferences() throws Exception {
        var schema=new ObjectMapper().readTree("{\"$ref\":\"https://example.invalid/schema\"}");
        assertEquals("KIVO_AUTHORITY",assertThrows(KivoException.class,()->Kivo.validateJson(
            Kivo.read("1"),schema,"json-compatible",new Limits(),null,"inline.json")).code());
    }
}

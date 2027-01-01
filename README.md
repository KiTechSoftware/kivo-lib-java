# Kivo for Java

A standalone Java 21 implementation of Kivo 1.0. Parsing, resolution,
canonical serialization and formatting run on the JVM without a Rust engine
or Kotlin runtime.

## Build

Install JDK 21 and run the Gradle wrapper

```sh
bash ./gradlew test build
```

On Windows use `gradlew.bat test build`. To install into your local Maven
repository, run `gradlew publishToMavenLocal`. The coordinates are
`com.kitechsoftware:kivo-java:0.1.0`.

## Usage

```java
import com.kitechsoftware.kivo.Kivo;
import com.kitechsoftware.kivo.Value;

var document = Kivo.read("server { port = 8080 }");
var root = (Value.Obj) document.root();
var server = (Value.Obj) root.get("server");
System.out.println(((Value.Num) server.get("port")).value());
System.out.println(Kivo.canonical(document.root()));
System.out.println(Kivo.format("port = 8080", Kivo.FormatMode.COMPACT));
```

`Kivo.read` returns the resolved value and declared schema associations.
Values retain exact canonical numbers, attributes, names and named array
entries. `Kivo.envelope` returns the lossless JSON representation.
`Kivo.parseSource` checks syntax without accessing resources, and
`Kivo.resolveSource` resolves the source later.

Imports are denied by default. Pass a `Kivo.Resolver` to the full
`Kivo.read` overload to authorize resources explicitly. The resolver receives
the source identity, path and resource kind and returns a `Kivo.Resource`
with a canonical identity and content. Throw `SecurityException` to deny
access. Configure processing budgets with `Limits`.

## Validation

```java
import com.kitechsoftware.kivo.*;
import java.util.List;

var document = Kivo.read("port = \"bad\"");
var schema = Kivo.read("properties { port { type = \"integer\"; required = true } }").root();
var errors = Kivo.validate(document, List.of(schema), new Limits(), null, "<input>");
System.out.println(errors);
```

Native validation returns diagnostics. Processing and invalid-schema errors
raise `KivoException` with a code, phase and optional UTF-8 byte span.
`Kivo.validateJson` supports JSON Schema 2020-12 using an explicit
`json-compatible` mapping. JSON mapping rejects attributes, namespaced names
and named array entries.


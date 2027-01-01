package com.kitechsoftware.kivo;

import java.util.*;

public sealed interface Value permits Value.Obj, Value.Arr, Value.Str, Value.Num, Value.Bool, Value.Nil {
    Map<Name, Value> attributes();
    record Name(String namespace, String local) implements Comparable<Name> {
        public Name(String local) { this("", local); }
        @Override public int compareTo(Name n) {
            int c = compareUnicode(namespace, n.namespace);
            return c != 0 ? c : compareUnicode(local, n.local);
        }
        static int compareUnicode(String a, String b) {
            var x = a.codePoints().iterator(); var y = b.codePoints().iterator();
            while (x.hasNext() && y.hasNext()) {
                int c = Integer.compare(x.nextInt(), y.nextInt()); if (c != 0) return c;
            }
            return Boolean.compare(x.hasNext(), y.hasNext());
        }
    }
    record Obj(Map<Name,Value> properties, Map<Name,Value> attributes,
               Map<String,String> namespaceBindings) implements Value {
        public Obj { properties=Map.copyOf(properties); attributes=Map.copyOf(attributes); namespaceBindings=Map.copyOf(namespaceBindings); }
        public Value get(String name) { return properties.get(new Name(name)); }
    }
    record Item(Name name, Value value) {}
    record Arr(List<Item> items, Map<Name,Value> attributes) implements Value {
        public Arr { items=List.copyOf(items); attributes=Map.copyOf(attributes); }
    }
    record Str(String value, Map<Name,Value> attributes) implements Value { public Str { attributes=Map.copyOf(attributes); } }
    record Num(String value, Map<Name,Value> attributes) implements Value { public Num { attributes=Map.copyOf(attributes); } }
    record Bool(boolean value, Map<Name,Value> attributes) implements Value { public Bool { attributes=Map.copyOf(attributes); } }
    record Nil(Map<Name,Value> attributes) implements Value { public Nil { attributes=Map.copyOf(attributes); } }
    static Value withAttributes(Value v, Map<Name,Value> a) {
        return switch(v) {
            case Obj x -> new Obj(x.properties(),a,x.namespaceBindings());
            case Arr x -> new Arr(x.items(),a);
            case Str x -> new Str(x.value(),a);
            case Num x -> new Num(x.value(),a);
            case Bool x -> new Bool(x.value(),a);
            case Nil x -> new Nil(a);
        };
    }
}

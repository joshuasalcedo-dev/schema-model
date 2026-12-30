# schema-model

A Java 25 engine for business models, records, and rules defined as data. The
same engine validates a customer record, evaluates a pricing rule, or moves a
facility through a lifecycle. Applications can store and update those
definitions at runtime.

[Documentation](https://joshuasalcedo-dev.github.io/schema-model/) · [Changelog](CHANGELOG.md)

## Showcase · Facility maintenance

A facility starts active. Putting it under maintenance requires a reason.
The transition saves the reason and the new state together, checks the record
version, and publishes an event that an application can forward to an audit log.

```java
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.Lifecycle;
import io.joshuasalcedo.schema.Lifecycle.Phase;
import io.joshuasalcedo.schema.Lifecycle.State;
import io.joshuasalcedo.schema.Lifecycle.Transition;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.engine.Engine;

import java.util.Map;

void main() {
    var engine = Engine.builder()
            .events(event -> IO.println(event.name()))
            .build();

    engine.models().saveLifecycle(Lifecycle.named("Facility maintenance").id("maintenance")
            .state(State.of("active", "Active", Phase.ACTIVE).asInitial())
            .state(State.of("under_maintenance", "Under maintenance", Phase.ON_HOLD))
            .transition(Transition.of("start_maintenance", "Start maintenance",
                            "under_maintenance", "active")
                    .requires("maintenanceReason")
                    .emits("facility.maintenance_started"))
            .build());

    engine.models().createModel(Model.entity("Facility")
            .field(Field.text("code").identity().required())
            .field(Field.state("status", "maintenance"))
            .field(Field.text("maintenanceReason"))
            .build());

    var facility = engine.create("facility", Map.of("code", "station-42"));
    var updated = engine.transition("facility", facility.id(), "start_maintenance",
            Map.of("maintenanceReason", "Roof leak"), facility.version());

    IO.println(updated.values().get("status")); // under_maintenance
}
```

The same engine supports CEL conditions, computed values, conditional field
requirements, and event reactions that update related records or run actions.
`RecordQuery` filters, sorts, and pages records. Storage and events plug in
through interfaces, and the showcase runs with the included in-memory adapters.

## Predefined value objects

`CommonObjects.installAll(engine.models())` adds every predefined value object:

- `ValueObjectLibrary`: a model for each value object of
  [value-object](https://central.sonatype.com/artifact/io.joshuasalcedo/value-object), named after its class (`Email` is
  `email`, `PhoneNumber` is `phone-number`). The Java class checks a value, given as text or as an object, and the record
  stores it as Java cleaned it up.
- `CommonObjects`: models written by hand, such as `person`, `company`, `bank-account` and `recurrence`.
- `MediaObjects`: `file`, `image`, `video` and `audio`, for uploads.

```java
CommonObjects.installAll(engine.models());
engine.models().createModel(Model.entity("Customer")
        .field(Field.text("id").identity().required())
        .field(Field.model("email", "email").required())
        .field(Field.model("phone", "phone-number"))
        .build());

engine.create("customer", Map.of("id", "c-1", "email", " Mia@Example.com ", "phone", "+63 917 123 4567"));
// email: {value=mia@example.com}, phone: {countryCode=63, nationalNumber=9171234567}
```

## From schema.org to a business model

The schema.org module has Java types for the vocabulary. A template can turn
selected properties of a type into a runtime model with its own required fields.

```java
var customer = SchemaOrgTemplate.of(Person.class)
        .id("customer")
        .select("name", "email", "birthDate")
        .require("name")
        .build();
```

The generator reads OpenAPI and SQL definitions and writes OpenAPI, PostgreSQL
DDL, JSON Schema, or Java records with validation.

## Typed fields

Use `Field.typed("total", "money")` to opt in to a named codec. The host registers a
`FieldCodec.Mapping<T>` through `Engine.builder().fieldCodecs(...)`. Decoding stores the
Java value in the record. The codec projects that value at the expression boundary.
In Java generation, use `JavaWriter(packageName, codecs, true)` to emit typed record
components and sealed interfaces for model hierarchies. The existing constructor
continues to generate open interfaces. JSON Schema and OpenAPI keep codec IDs in
`x-field-codec` metadata.

## Maven coordinates

Java 25 or newer. All artifacts use the group `io.joshuasalcedo` and version
`2.0.0`.

| Artifact | Includes |
| --- | --- |
| `schema-model` | Default dependency. Brings in `schema-model-core`. |
| `schema-model-core` | Runtime engine, validation, CEL rules, and in-memory adapters. |
| `schema-model-schemaorg` | Generated schema.org Java types and runtime model templates. |
| `schema-model-generator` | Importers and exporters for schema definitions. |

```xml
<dependency>
    <groupId>io.joshuasalcedo</groupId>
    <artifactId>schema-model</artifactId>
    <version>2.0.0</version>
</dependency>
```

```kotlin
implementation("io.joshuasalcedo:schema-model:2.0.0")
```

[Apache License 2.0](LICENSE)

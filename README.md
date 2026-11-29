# schema-model

Describe a business in code, store data that always fits that description, and write its logic as data that one
engine runs. Add a model or an action at runtime and it is live: stored, checked and callable, with no new code,
table or endpoint. This is how metadata-driven platforms such as Salesforce or ServiceNow work.

- **Models**: entities and value objects with typed fields (text, numbers, dates, times, durations, choices, email,
  phone, URL, UUID, JSON, other models, files),
  identity fields, patterns, and invariants written in CEL
- **Records**: stored instances of entity models, always checked against their model; filtered, sorted and paged
  with `RecordQuery`
- **Actions**: business logic as data: input fields, rules (CEL) that must hold, steps that set fields, call Java
  handlers or emit events. All or nothing
- **Business rules**: fields required or read-only when a condition holds, unique, immutable, with defaults or
  computed; equality fields that keep duplicates out; invariants that warn, apply conditionally or read linked records
- **Reactions**: processes as data: when a record is created, changed, deleted or moved, create, change or delete
  others, run actions or emit events
- **Ports and adapters**: storage, files and events plug in; in-memory adapters are included
- **Lifecycles**: the states a record goes through and the moves between them, enforced on records: the state
  changes only through a transition, which checks its condition and required fields; people name and colour the
  states, code reads each state's fixed phase
- **Taxonomies**: lists or trees of terms records are classified under (`IS_A('facility-types', x, 'station')`)
- **Decision tables**: rules as a spreadsheet, one row per rule (`DECIDE('sla', record).responseTime`)
- **Spreadsheet functions** in expressions: `SUM`, `IF`, `ROUND`, `DATE_ADD`, `DAYS_BETWEEN`, `FORMAT`, `TO_CASE`,
  `IN_WORDS`, `MONEY` and more
- **Predefined value objects**: Money, EmailAddress, Address, countries, currencies
- **Inheritance**: a model extends others of its kind and has their fields (`Model.entity("Person").parent("thing")`);
  a field holding a parent takes its subtypes
- **schema.org**: the whole vocabulary as Java types and templates for models, in `schema-model-schemaorg`
- **Generator**: OpenAPI and SQL in; OpenAPI, SQL, JSON Schema and self-checking Java records out, in
  `schema-model-generator`
- **AI assistance**: a port for an AI that drafts and explains models; what it suggests is checked before it is saved
- One dependency: Google's [CEL](https://github.com/google/cel-java)

Documentation: <https://joshuasalcedo-dev.github.io/schema-model/>

## Add it

Maven:

```xml
<dependency>
    <groupId>io.joshuasalcedo</groupId>
    <artifactId>schema-model</artifactId>
    <version>1.0.0</version>
</dependency>
```

Gradle:

```kotlin
implementation("io.joshuasalcedo:schema-model:1.0.0")
```

Java 25. `schema-model` brings in `schema-model-core`, which holds the code; depending on either works.

## Quick start

```java
Engine engine = Engine.builder().build();                 // everything in memory

engine.models().createModel(Model.entity("Customer")
        .field(Field.text("id").identity().required())
        .field(Field.text("email").required().pattern(".+@.+"))
        .field(Field.choice("status", "active", "closed").required())
        .build());

engine.defineAction(Action.named("CloseAccount")
        .on("customer")
        .input(Field.text("reason").required())
        .require("record.status == 'active'", "only active accounts can be closed")
        .set("status", "'closed'")
        .emit("customer.closed")
        .build());

engine.create("customer", Map.of("id", "c-1", "email", "a@example.com", "status", "active"));
engine.run("CloseAccount", "c-1", Map.of("reason", "moved away"));
```

A value object with a rule across its fields:

```java
Model.valueObject("DateRange")
        .field(Field.date("startDate").required())
        .field(Field.date("endDate").required())
        .invariant("value.endDate >= value.startDate", "the end date is before the start date")
        .build();
```

A lifecycle, a taxonomy and a decision table, all business data stored and changed at runtime like models:

```java
Lifecycle.named("Facility lifecycle")
        .state(State.of("active", "Active", Phase.ACTIVE).asInitial().withColor("#16A34A"))
        .state(State.of("under_maintenance", "Under maintenance", Phase.ON_HOLD))
        .state(State.of("decommissioned", "Decommissioned", Phase.RETIRED).asTerminal())
        .transition(Transition.of("start_maintenance", "Start maintenance", "under_maintenance", "active"))
        .transition(Transition.of("finish_maintenance", "Finish maintenance", "active", "under_maintenance"))
        .transition(Transition.of("decommission", "Decommission", "decommissioned", "active", "under_maintenance"))
        .build();

Taxonomy.named("Facility types")
        .term("station", "Station")
        .term("platform", "Platform", "station")     // under station
        .build();

DecisionTable.named("SLA")
        .input("priority").input("contractType")
        .output("responseTime").output("penalty")
        .row("'emergency'", "-", "'PT4H'", "1.0")
        .row("'high'", "'comprehensive'", "'PT8H'", "0.5")
        .row("-", "-", "'P5D'", "0")                 // "-" matches anything
        .build();
```

A record follows a lifecycle through its state field, and moves only through a transition:

```java
engine.models().createModel(Model.entity("Facility")
        .field(Field.text("code").identity().required())
        .field(Field.state("status", "facility-lifecycle"))      // starts in the initial state
        .field(Field.text("maintenanceReason"))
        .build());

engine.transition("facility", "f-1", "start_maintenance", Map.of("maintenanceReason", "roof leak"), 0);
engine.transitions("facility", "f-1");                            // the moves it can make now
```

Reading records a page at a time:

```java
RecordPage page = engine.query(RecordQuery.of("facility")
        .where("status", Op.IN, List.of("active", "under_maintenance"))
        .where("name", Op.CONTAINS, "north")
        .sortBy("name")
        .page(0, 25)
        .build());
page.records();   // this page
page.total();     // how many match in all
```

schema.org as Java types, and as templates for models (add `io.joshuasalcedo:schema-model-schemaorg`):

```java
Person ana = new PersonImpl();
ana.setWorksFor(new LocalBusinessImpl());                         // a LocalBusiness is an Organization (and a Place)

Model customer = SchemaOrgTemplate.of(Person.class)               // pick the fields you want
        .id("customer").select("name", "email", "birthDate").require("name").build();
```

`schema-model-schemaorg/generate.py` makes the types from schema.org's published vocabulary; run it again for a
newer one.

Converting between formats (add `io.joshuasalcedo:schema-model-generator`):

```shell
java -cp schema-model-generator.jar io.joshuasalcedo.schema.generator.Generator      --from sql schema.sql --to java --package com.example.model --out src/main/java --schema-org
```

Reads `openapi` and `sql`; writes `openapi`, `sql`, `jsonschema` and `java` (records that check their values when
made, with no library).

Business rules and a process:

```java
engine.models().createModel(Model.entity("Order")
        .field(Field.text("number").identity().required())
        .field(Field.model("customer", "customer").required())
        .field(Field.date("placedOn").defaultValue("today"))
        .field(Field.model("lines", "line").repeated())
        .field(Field.decimal("total").scale(2).computed("SUM(value.lines.map(l, l.amount))"))
        .field(Field.choice("status", "draft", "placed", "cancelled"))
        .field(Field.text("cancelReason").requiredWhen("value.status == 'cancelled'"))
        .invariant(Invariant.of("value.total <= linked.customer.creditLimit", "over the credit limit").asWarning())
        .build());

engine.defineReaction(Reaction.named("ThankBigOrders")
        .on("order.created").when("after.total > 10000.0")
        .create("note", Map.of("text", "'thank ' + after.customer"))
        .build());

engine.check("order", null, values);   // problems and warnings, without saving
```

Relationships: `Field.model("customer", "customer")` points to one record (many-to-one), `.repeated()` to several
(many-to-many); the other side is a query, `RecordQuery.of("order").where("customer", "c-1")` (one-to-many).

A cell is `-` (any), a value (`'high'`, `5`), a comparison (`> 1000`), a range (`[1..10]`) or a list
(`in ['a', 'b']`); the first matching row answers.

## Errors

Every refusal is a `SchemaException`. Its `reason()` says why (invalid, not found, already exists, in use, rule
failed, conflict), and its `problems()` list every mistake at once, each with a path to where it is, so a form can
show them all.

## What you implement

Nothing, to start: every port has a default, so `Engine.builder().build()` runs entirely in memory. To keep data
in your database or hear about changes, implement the interfaces in `io.joshuasalcedo.schema.port.out` (and
`ActionHandler` for custom logic) and hand them to the builder.

| Interface | Implement it to | Methods | Default |
|---|---|---|---|
| `ModelRepository` | keep models in a database | `findAll()`, `findById(id)`, `save(model)`, `delete(id)` | `InMemoryModelRepository` |
| `RecordRepository` | keep records in a database | `findAll(model)`, `find(model, id)`, `save(record)` → boolean, `delete(model, id, version)` → boolean; optionally `query(query)` to filter in the database (it filters `findAll` in memory otherwise) | `InMemoryRecordRepository` |
| `ActionRepository` | keep action definitions in a database | `findAll()`, `find(name)`, `save(action)`, `delete(name)` | `InMemoryActionRepository` |
| `LifecycleRepository` | keep lifecycles in a database | `findAll()`, `findById(id)`, `save(lifecycle)`, `delete(id)` | `InMemoryLifecycleRepository` |
| `TaxonomyRepository` | keep taxonomies in a database | `findAll()`, `findById(id)`, `save(taxonomy)`, `delete(id)` | `InMemoryTaxonomyRepository` |
| `DecisionRepository` | keep decision tables in a database | `findAll()`, `findById(id)`, `save(table)`, `delete(id)` | `InMemoryDecisionRepository` |
| `FileStore` | keep uploaded files (S3, R2, a disk) | `put(name, contentType, content)`, `open(location)`, `exists(location)`, `delete(location)` | `InMemoryFileStore` (`DirectoryFileStore` for a folder) |
| `RecordEvents` | hear every saved record change (message bus, audit log) | `publish(event)` | `RecordEvents.none()` |
| `ModelEvents` | hear every model change | `created(model)`, `updated(before, after)`, `deleted(model)` | `ModelEvents.none()` |
| `VocabularyProvider` | check the glossary terms models point to | `current()` | any term accepted |
| `ModelAssistant` | let an AI draft, change and explain models (`engine.assistance()` checks its answers) | `draft(description, schema)`, `improve(model, instruction, schema)`, `explain(model, schema)` | `ModelAssistant.none()` |
| `ActionHandler` (`engine`) | run Java code an action calls by name (`Step.Call`) | `handle(context)` | none: register only what your actions call |

Everything that reaches a port has already been checked, so adapters only store and forward. The one rule an
adapter keeps itself: `RecordRepository.save` stores a record only if the stored version is `record.version() - 1`
(version 1 means "must not exist yet"), and `delete` only if the version matches; both return false otherwise. In
SQL that is `UPDATE ... WHERE version = ?` plus a unique key on `(model, id)`. That is how two writers never
overwrite each other.

Wiring them in:

```java
Engine engine = Engine.builder()
        .models(new ModelService(new JdbcModelRepository(db), new JdbcTaxonomyRepository(db),
                                 new JdbcDecisionRepository(db), new JdbcLifecycleRepository(db),
                                 myGlossary, myModelEvents))
        .records(new JdbcRecordRepository(db))
        .actions(new JdbcActionRepository(db))
        .files(new DirectoryFileStore(Path.of("uploads")))
        .events(event -> bus.publish(event.name(), event))        // RecordEvents
        .handler("billing.refund", context -> refunds.issue(context))
        .build();
```

`Jdbc...Repository`, `myGlossary` and the rest are yours; `ModelService`, `DirectoryFileStore` and the in-memory
adapters come with the library.

## Packages

| Package | What it holds |
|---|---|
| `io.joshuasalcedo.schema` | `Model`, `Field`, `Schema`, `Lifecycle`, `Taxonomy`, `TextCase`, the rules (`SchemaValidator`) and quality checks (`SchemaAnalysis`) |
| `...schema.record` | Records, checked and converted against their model |
| `...schema.action` | Actions: input, CEL rules, steps; decision tables; the functions expressions can call |
| `...schema.engine` | The `Engine` that runs everything, and Java handlers actions can call |
| `...schema.port.in` / `port.out` | What callers use (`Platform`, `ModelDesign`); what an application plugs in (storage, events, vocabulary) |
| `...schema.adapter` | In-memory adapters for the outbound ports |
| `...schema.predefined` | Money, EmailAddress, Address, countries, currencies |
| `...schema.rules` | Ready-made rules (templates that become invariants) and named text patterns |
| `...schema.text` | Values as text for people: formats and labels |

## Build

```shell
mvn verify                                          # tests, plus the sources and Javadoc jars
mvn -pl schema-model-core compile pretty-docs:generate   # the site in schema-model-core/target/pretty-docs
```

Modules: `schema-model-parent` (the parent pom), `schema-model-core` (the code), `schema-model` (no code of its own;
brings in core, so existing applications keep their dependency), `schema-model-schemaorg` (schema.org as Java types and templates), `schema-model-generator` (format conversion).

Releases: write the version's section in `CHANGELOG.md`, tag `vX.Y.Z` and push; the Release workflow signs and
publishes every module to Maven Central, makes the GitHub release and publishes the changelog to
<https://api.swaswa.cloud/changelogs/schema-model>. The Docs workflow
publishes the site to GitHub Pages on every push to main.

## Licence

[Apache License 2.0](LICENSE)

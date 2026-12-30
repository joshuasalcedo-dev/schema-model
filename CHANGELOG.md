# Changelog

## 2.0.0 — 2026-12-30

- The predefined value objects are now made from the Java classes of `io.joshuasalcedo:value-object` 2.0.1: every record
  of the library is a model, checked and printed by its class
- New: `ValueObjectLibrary`, `CommonObjects` (12 models the first library version had no class for) and `MediaObjects`
- `CommonObjects.installAll(...)` adds them all in dependency order

Breaking:

- `ValueObjects`, `JavaEnums` and `ValueObjectFormats` are gone; use `CommonObjects.installAll(...)` instead of
  `ValueObjects.install(...)`
- Models are named after the library's classes, so `email-address` is now `email`
- `schema-model-core` now depends on `io.joshuasalcedo:value-object`

Also has everything of 1.1.0, which was not published to Maven Central.

## 1.1.0 — 2026-11-30

- Added opt-in, host-registered codecs for typed record fields and explicit wire projection.
- Java generation can emit codec-backed component types and sealed model interfaces.
- JSON Schema and OpenAPI preserve typed field codec IDs. OpenAPI import reads those IDs.

## 1.0.0 — 2026-11-27

- Lifecycles now run on records: a model gets a state field (`Field.state("status", "facility-lifecycle")`), a new
  record starts in the initial state, and the state changes only through `Platform.transition(...)`, which checks
  where the move may start, its required fields and its condition, and publishes its event
- `Platform.transitions(model, id)`: the moves a record can make now, for buttons on a screen
- A record in a RETIRED state no longer changes; a lifecycle cannot be deleted while a model uses it, nor lose a
  state records are in
- Record queries: `Platform.query(RecordQuery)` filters (equal, not equal, less/greater than, in, contains, starts
  with, present, absent), sorts and pages records, and says how many match in all
- `RecordRepository.query` for database adapters to filter in the database; it defaults to filtering in memory, so
  existing adapters keep working
- New field types: TIME, DURATION, JSON, UUID, URL, PHONE and EMAIL
- Inheritance: a model extends one or more models of its kind (`Model.entity("Person").parent("thing")`) and has
  their fields and invariants; a field holding a parent also takes its subtypes, and an embedded value object names
  its subtype with `"@type"`. A parent cannot change in a way that breaks a child, nor be deleted while extended
- `ModelDesign.createModels(...)`: adds models that point to or extend each other in one go
- Business rules on fields: `requiredWhen(...)`, `readOnlyWhen(...)` (e.g. `phase == 'DONE'`), `unique()`,
  `immutable()`, `defaultValue(...)` (e.g. `today`) and `computed(...)` (recalculated on every save, never given)
- Equality: `Model.equalBy("firstName", "lastName", "birthDate")`; a second record equal on those fields is refused
  as a duplicate, and value objects compare by them
- Invariants can apply only when a condition holds (`.when(...)`), can warn instead of refuse (`.asWarning()`; the
  warnings come with the change's event) and can read the records a record points to (`linked.customer.creditLimit`)
- A rule that reads a field with no value does not apply, as SQL's CHECK with NULL; no `has()` guard is needed
- `Platform.check(model, id, values)`: what a save would say, problems and warnings, without saving
- Reactions: processes as data. `Reaction.named(...).on("customer.created").when(...)` then creates, updates or
  deletes records, runs actions or emits events; they can set each other off (a loop is stopped) and a failed one is
  reported as `reaction.failed` without undoing the change that set it off
- New module `schema-model-schemaorg`: the whole schema.org vocabulary as Java (807 types as interfaces with plain
  implementations, 95 enumerations as enums, 1,449 properties), packaged by schema.org branch and generated from
  schema.org by `generate.py`. Each type is also a template: `SchemaOrgTemplate.of(Person.class).select("name",
  "email").build()` makes a schema-model model from the fields you pick
- New module `schema-model-generator`: reads OpenAPI (models, `allOf` as inheritance, command paths as actions
  with `x-rules`/`x-steps`) and SQL `CREATE TABLE` (keys, foreign keys, enums, checks); writes OpenAPI, PostgreSQL,
  JSON Schema and Java records that check their own values with the JDK alone; schema.org fills in descriptions
  for names it knows. From code or the command line
- An AI port: `ModelAssistant` (draft models from a description, change one as asked, explain one), given to
  `Engine.builder().assistant(...)`; `engine.assistance()` checks every suggestion before anything is saved
- The project is split into modules: `schema-model-core` holds the code, `schema-model` brings it in, so
  applications that depend on `io.joshuasalcedo:schema-model` need no change
- The generator carries the new rules: SQL `UNIQUE`, `DEFAULT`; OpenAPI `x-` extensions both ways; Java records
  compare by the equality fields
- Breaking for code that implements `Platform` or `ModelDesign` itself (not for applications that use `Engine`): they
  have new methods; and a `switch` over `FieldType` without a `default` needs the new types

## 0.2.0 — 2026-11-21

- Lifecycles, taxonomies and decision tables, stored and changed at runtime like models
- Spreadsheet functions in expressions: `SUM`, `IF`, `ROUND`, `DATE_ADD`, `DAYS_BETWEEN`, `FORMAT` and more

## 0.1.0 — 2026-10-21

- Models (entities and value objects) with typed fields and invariants, records checked against them, and actions
  (CEL rules, set steps, events, Java handlers) run by one engine; storage and events plug in through ports

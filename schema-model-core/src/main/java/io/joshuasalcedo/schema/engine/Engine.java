package io.joshuasalcedo.schema.engine;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.FieldType;
import io.joshuasalcedo.schema.Lifecycle;
import io.joshuasalcedo.schema.Finding;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.SchemaException;
import io.joshuasalcedo.schema.SchemaProblem;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.action.ActionValidator;
import io.joshuasalcedo.schema.action.Expressions;
import io.joshuasalcedo.schema.action.Rule;
import io.joshuasalcedo.schema.action.Step;
import io.joshuasalcedo.schema.adapter.InMemoryActionRepository;
import io.joshuasalcedo.schema.adapter.InMemoryRecordRepository;
import io.joshuasalcedo.schema.application.ModelService;
import io.joshuasalcedo.schema.port.in.ModelDesign;
import io.joshuasalcedo.schema.port.in.Platform;
import io.joshuasalcedo.schema.port.out.ActionRepository;
import io.joshuasalcedo.schema.port.out.RecordEvents;
import io.joshuasalcedo.schema.port.out.RecordEvents.RecordEvent;
import io.joshuasalcedo.schema.port.out.RecordRepository;
import io.joshuasalcedo.schema.record.Record;
import io.joshuasalcedo.schema.record.RecordPage;
import io.joshuasalcedo.schema.record.RecordQuery;
import io.joshuasalcedo.schema.record.RecordValues;

/**
 * The one engine that runs everything defined through {@link Platform}. Calls are serialized within an engine;
 * record versions protect against other engines writing the same data.
 * <pre>{@code
 * Engine engine = Engine.builder()
 *         .handler("billing.refund", ctx -> ctx.values().put("refunded", true))
 *         .events(event -> nats.publish(event.name(), ...))
 *         .build();                      // in memory unless repositories are given
 * engine.models().createModel(...);
 * engine.defineAction(...);
 * engine.run("CloseAccount", "c-123", Map.of("reason", "moved away"));
 * }</pre>
 */
public final class Engine implements Platform {

    private final ModelDesign models;
    private final RecordRepository records;
    private final ActionRepository actions;
    private final io.joshuasalcedo.schema.port.out.ReactionRepository reactions;
    /** Warnings from the last save on this thread, for the events of that save. */
    private List<String> lastWarnings = List.of();
    /** How deep reactions are running on this thread. */
    private final ThreadLocal<Integer> reactionDepth = ThreadLocal.withInitial(() -> 0);
    private final RecordEvents events;
    private final io.joshuasalcedo.schema.port.out.FileStore files;
    private final long maxFileBytes;
    private final Map<String, ActionHandler> handlers;
    private final Clock clock;
    private final Expressions expressions = new Expressions();
    private final io.joshuasalcedo.schema.record.FieldCodecs codecs;
    private final ModelDesign guardedModels;
    private final io.joshuasalcedo.schema.application.Assistance assistance;

    private Engine(Builder b) {
        this.models = b.models;
        this.records = b.records;
        this.actions = b.actions;
        this.reactions = b.reactions;
        this.events = b.events;
        this.files = b.files;
        this.maxFileBytes = b.maxFileBytes;
        this.handlers = Map.copyOf(b.handlers);
        this.clock = b.clock;
        this.codecs = b.codecs;
        this.guardedModels = new GuardedModels();
        this.assistance = new io.joshuasalcedo.schema.application.Assistance(
                guardedModels, b.assistant, handlers.keySet(), this::defineAction);
    }

    /**
     * Starts configuring an engine. Every port defaults to an in-memory or no-op adapter, so
     * {@code Engine.builder().build()} is a working platform.
     *
     * @return a builder
     */
    public static Builder builder() {
        return new Builder();
    }

    @Override
    public ModelDesign models() {
        return guardedModels;
    }

    /**
     * Help from the AI assistant given to the builder: drafts models from a description, changes a model as asked
     * or explains one. What it suggests comes back checked and is saved only when applied.
     *
     * @return the assistance; with no assistant configured, every answer says so
     */
    public io.joshuasalcedo.schema.application.Assistance assistance() {
        return assistance;
    }

    // --- actions -------------------------------------------------------------------------------------------

    @Override
    public synchronized Action defineAction(Action action) {
        List<SchemaProblem> problems = ActionValidator.validate(action, models.schema(), handlers.keySet(),
                                                                expressions);
        if (!problems.isEmpty()) {
            throw new SchemaException(problems);
        }
        actions.save(action);
        return action;
    }

    @Override
    public synchronized void removeAction(String name) {
        if (actions.find(name).isEmpty()) {
            throw new SchemaException(SchemaException.Reason.NOT_FOUND, name, "action '" + name + "' was not found");
        }
        actions.delete(name);
    }

    @Override
    public Optional<Action> action(String name) {
        return actions.find(name);
    }

    @Override
    public List<Action> actions() {
        return actions.findAll();
    }

    @Override
    public synchronized Record run(String actionName, String recordId, Map<String, ?> rawInput) {
        Action action = actions.find(actionName).orElseThrow(
                () -> new SchemaException(SchemaException.Reason.NOT_FOUND, actionName,
                                          "action '" + actionName + "' was not found"));
        Schema schema = models.schema();
        Model model = schema.requireModel(action.model());

        RecordValues.Result input = RecordValues.convert(ActionValidator.inputModel(action), schema,
                                                         rawInput == null ? Map.of() : rawInput, "input",
                                                         clock.instant(), RecordValues.Extras.NONE, codecs);
        requireValid(input);
        requireReferencesExist(input);

        Record before = null;
        if (action.target() == Action.Target.EXISTING) {
            if (recordId == null || recordId.isBlank()) {
                throw new SchemaException(SchemaException.Reason.INVALID, "recordId",
                                          "action '" + actionName + "' runs on an existing " + model.displayName()
                                          + "; give its ID");
            }
            before = records.find(model.id(), recordId).orElseThrow(() -> recordNotFound(model.id(), recordId));
        }

        Instant now = clock.instant();
        Map<String, Object> values = new LinkedHashMap<>(before == null ? Map.of() : before.values());
        List<String> emitted = new ArrayList<>();
        Map<String, Object> linked = linked(model, values, ActionValidator.inputModel(action), input.values());

        for (int i = 0; i < action.rules().size(); i++) {
            Rule rule = action.rules().get(i);
            Object result = evaluate(rule.expression(), values, input.values(), linked, now,
                                     "action.rules[" + i + "]");
            if (!Boolean.TRUE.equals(result)) {
                throw new SchemaException(SchemaException.Reason.RULE_FAILED, "action.rules[" + i + "]",
                                          rule.message());
            }
        }

        ActionContext context = new ActionContext(action, before, values, input.values(), now, emitted, records);
        for (int i = 0; i < action.steps().size(); i++) {
            switch (action.steps().get(i)) {
                case Step.Set set -> {
                    Object result = evaluate(set.expression(), values, input.values(), linked, now,
                                             "action.steps[" + i + "]");
                    if (isNull(result)) {
                        values.remove(set.field());
                    } else {
                        values.put(set.field(), result);
                    }
                }
                case Step.Call call -> {
                    ActionHandler handler = handlers.get(call.handler());
                    if (handler == null) {
                        throw new SchemaException(SchemaException.Reason.INVALID, "action.steps[" + i + "].handler",
                                                  "no handler is registered as '" + call.handler() + "'");
                    }
                    handler.handle(context);
                }
                case Step.Emit emit -> emitted.add(emit.event());
            }
        }

        Record after = store(model, schema, before, values, false);
        List<String> warnings = lastWarnings;
        String change = before == null ? "created" : "updated";
        publish(new RecordEvent(model.id() + "." + change, action.name(), before, after, warnings));
        for (String event : emitted) {
            publish(new RecordEvent(event, action.name(), before, after, warnings));
        }
        return after;
    }

    // --- records -------------------------------------------------------------------------------------------

    @Override
    public synchronized Record create(String modelId, Map<String, ?> values) {
        Schema schema = models.schema();
        Model model = schema.requireModel(modelId);
        refuseComputed(model, values);
        Record created = store(model, schema, null, values, false);
        publish(new RecordEvent(model.id() + ".created", "", null, created, lastWarnings));
        return created;
    }

    @Override
    public synchronized Record update(String modelId, String id, Map<String, ?> changes, long expectedVersion) {
        Schema schema = models.schema();
        Model model = schema.requireModel(modelId);
        Record before = records.find(modelId, id).orElseThrow(() -> recordNotFound(modelId, id));
        if (expectedVersion > 0 && expectedVersion != before.version()) {
            throw conflict(before);
        }
        refuseComputed(model, changes);
        Record after = store(model, schema, before, merge(before, changes), false);
        publish(new RecordEvent(model.id() + ".updated", "", before, after, lastWarnings));
        return after;
    }

    @Override
    public synchronized void delete(String modelId, String id) {
        Schema schema = models.schema();
        Record stored = records.find(modelId, id).orElseThrow(() -> recordNotFound(modelId, id));
        List<String> referrers = referrers(schema, modelId, id);
        if (!referrers.isEmpty()) {
            throw new SchemaException(SchemaException.Reason.IN_USE, stored.key(),
                                      stored.key() + " is referred to by " + String.join(", ", referrers));
        }
        if (!records.delete(modelId, id, stored.version())) {
            throw conflict(stored);
        }
        publish(new RecordEvent(modelId + ".deleted", "", stored, null));
    }

    @Override
    public Optional<Record> get(String model, String id) {
        return records.find(model, id);
    }

    @Override
    public List<Record> list(String model) {
        return records.findAll(model);
    }

    @Override
    public RecordPage query(RecordQuery query) {
        Schema schema = models.schema();
        Model model = schema.requireModel(query.model());
        List<SchemaProblem> problems = new ArrayList<>();
        if (!model.isEntity()) {
            problems.add(new SchemaProblem("query.model", "query.model: " + model.displayName()
                                                          + " is a value object; it has no records of its own"));
        }
        List<RecordQuery.Filter> filters = new ArrayList<>();
        for (int i = 0; i < query.filters().size(); i++) {
            RecordQuery.Filter filter = query.filters().get(i);
            String at = "query.filters[" + i + "]";
            Field field = queryField(model, schema, filter.field(), at + ".field", problems);
            if (field == null) {
                continue;
            }
            RecordQuery.Op op = filter.op();
            Object value = null;
            switch (op) {
                case PRESENT, ABSENT -> {
                }
                case CONTAINS, STARTS_WITH -> {
                    if (!TEXT_LIKE.contains(field.type())) {
                        problems.add(new SchemaProblem(at + ".op", at + ".op " + op + " is only for text fields "
                                                                   + TEXT_LIKE));
                    } else if (filter.value() == null || String.valueOf(filter.value()).isEmpty()) {
                        problems.add(new SchemaProblem(at + ".value", at + ".value is required"));
                    } else {
                        value = String.valueOf(filter.value());
                    }
                }
                case IN -> {
                    if (!(filter.value() instanceof java.util.Collection<?> options) || options.isEmpty()) {
                        problems.add(new SchemaProblem(at + ".value", at + ".value: give a list of one or more values"));
                    } else {
                        List<Object> converted = new ArrayList<>();
                        int k = 0;
                        for (Object option : options) {
                            converted.add(filterValue(field, schema, option, at + ".value[" + k++ + "]", problems));
                        }
                        value = converted;
                    }
                }
                case LT, LTE, GT, GTE -> {
                    if (field.type() == FieldType.BOOLEAN || field.type() == FieldType.MODEL
                        || field.type() == FieldType.JSON) {
                        problems.add(new SchemaProblem(at + ".op", at + ".op " + op + " does not apply to "
                                                                   + field.type() + " fields"));
                    } else {
                        value = filterValue(field, schema, filter.value(), at + ".value", problems);
                    }
                }
                case EQ, NE -> {
                    if (field.type() == FieldType.JSON) {
                        problems.add(new SchemaProblem(at + ".op", at + ".op " + op + " does not apply to JSON "
                                                                   + "fields; use PRESENT or ABSENT"));
                    } else {
                        value = filterValue(field, schema, filter.value(), at + ".value", problems);
                    }
                }
            }
            filters.add(new RecordQuery.Filter(field.name(), op, value));
        }
        for (int i = 0; i < query.sort().size(); i++) {
            String at = "query.sort[" + i + "].field";
            Field field = queryField(model, schema, query.sort().get(i).field(), at, problems);
            if (field != null && field.repeated()) {
                problems.add(new SchemaProblem(at, at + " '" + field.name() + "' holds a list; sort by one value"));
            }
        }
        if (!problems.isEmpty()) {
            throw new SchemaException(problems);
        }
        return records.query(new RecordQuery(model.id(), filters, query.sort(), query.offset(), query.limit()));
    }

    private static final java.util.Set<FieldType> TEXT_LIKE = java.util.EnumSet.of(
            FieldType.TEXT, FieldType.EMAIL, FieldType.URL, FieldType.PHONE, FieldType.UUID);

    /** A field a query may filter or sort by: one of the model's, holding a plain value or a record's ID. */
    private static Field queryField(Model model, Schema schema, String name, String at, List<SchemaProblem> problems) {
        Field field = model.field(name).orElse(null);
        if (field == null) {
            problems.add(new SchemaProblem(at, at + " '" + name + "' is not a field of " + model.displayName()));
            return null;
        }
        if (field.type() == FieldType.MODEL && schema.model(field.model()).map(Model::isValueObject).orElse(true)) {
            problems.add(new SchemaProblem(at, at + " '" + name + "' holds a value object; filter by a field that "
                                               + "holds a single value"));
            return null;
        }
        return field;
    }

    /** A filter value in the field's type, cleaned up as the field cleans up what is stored. */
    private Object filterValue(Field field, Schema schema, Object raw, String at, List<SchemaProblem> problems) {
        if (raw == null) {
            problems.add(new SchemaProblem(at, at + " is required; use PRESENT or ABSENT to ask for a value or none"));
            return null;
        }
        // the field's type and clean-ups, without the rules a single stored value must keep
        Field loose = new Field(field.name(), field.type(), "", field.model(), field.choices(), false, false, false,
                                "", "", field.normalize(), null, null, null, null, field.scale(), "",
                                io.joshuasalcedo.schema.TextFormat.PLAIN, "", io.joshuasalcedo.schema.FieldRules.NONE, field.codec());
        Model probe = Model.valueObject("Query").id("query").field(loose).build();
        Map<String, Object> input = new HashMap<>();
        input.put(field.name(), raw);
        RecordValues.Result result = RecordValues.convert(probe, schema, input, "query", clock.instant(), RecordValues.Extras.NONE, codecs);
        if (!result.valid()) {
            result.problems().forEach(p -> problems.add(new SchemaProblem(at, at + ": " + p.message())));
            return null;
        }
        return result.values().get(field.name());
    }

    @Override
    public io.joshuasalcedo.schema.record.RecordCheck check(String modelId, String id, Map<String, ?> values) {
        synchronized (this) {
            Schema schema = models.schema();
            Model model = schema.requireModel(modelId);
            Record before = id == null ? null : records.find(modelId, id).orElseThrow(() -> recordNotFound(modelId, id));
            try {
                Map<String, ?> input = values == null ? Map.of() : values;
                refuseComputed(model, input);
                store(model, schema, before, before == null ? input : merge(before, input), false, true);
                return new io.joshuasalcedo.schema.record.RecordCheck(
                        List.of(), lastWarnings.stream().map(w -> new SchemaProblem("record", w)).toList());
            } catch (SchemaException e) {
                return new io.joshuasalcedo.schema.record.RecordCheck(e.problems(), List.of());
            }
        }
    }

    private static Map<String, Object> merge(Record before, Map<String, ?> changes) {
        Map<String, Object> merged = new HashMap<>(before.values());
        changes.forEach((field, value) -> {
            if (value == null) {
                merged.remove(field);
            } else {
                merged.put(field, value);
            }
        });
        return merged;
    }

    /** A computed field is made, never given. */
    private static void refuseComputed(Model model, Map<String, ?> values) {
        List<SchemaProblem> problems = new ArrayList<>();
        for (Field f : model.fields()) {
            if (f.rules().isComputed() && values.get(f.name()) != null) {
                problems.add(new SchemaProblem("record." + f.name(), "record." + f.name()
                                                                     + " is computed; it cannot be given"));
            }
        }
        if (!problems.isEmpty()) {
            throw new SchemaException(problems);
        }
    }

    /** Fills in the defaults of the fields a new record was not given. */
    private Map<String, ?> withDefaults(Model model, Schema schema, Map<String, ?> values) {
        Map<String, Object> out = null;
        for (Field f : model.fields()) {
            String expression = f.rules().defaultValue();
            if (expression.isEmpty() || values.get(f.name()) != null) {
                continue;
            }
            Map<String, Object> variables = new HashMap<>(Expressions.clock(clock.instant()));
            variables.put("value", RecordValues.toExpressionValue(values, codecs));
            variables.put("phase", phase(schema, model, values));
            Object v;
            try {
                v = expressions.eval(expression, variables, schema);
            } catch (IllegalArgumentException e) {
                if (Expressions.missingValue(e)) {
                    continue; // made from a value that was not given: no default
                }
                throw new SchemaException(SchemaException.Reason.INVALID, "record." + f.name(),
                                          "record." + f.name() + " default could not be made: " + e.getMessage());
            }
            if (!isNull(v)) {
                if (out == null) {
                    out = new LinkedHashMap<>(values);
                }
                out.put(f.name(), v);
            }
        }
        return out == null ? values : out;
    }

    /** The lifecycle phase of the values' state, e.g. ACTIVE; empty when the model has no lifecycle. */
    private static String phase(Schema schema, Model model, Map<String, ?> values) {
        for (Field f : model.fields()) {
            if (f.isState()) {
                Object state = values.get(f.name());
                return schema.lifecycle(f.lifecycle())
                        .flatMap(l -> l.state(state == null ? l.initialState().code() : String.valueOf(state)))
                        .map(s -> s.phase().name()).orElse("");
            }
        }
        return "";
    }

    /** Immutable fields keep their value; read-only-when fields keep theirs while the record as it was says so. */
    private void requireChangesAllowed(Model model, Schema schema, Record before, Map<String, Object> after) {
        List<SchemaProblem> problems = new ArrayList<>();
        Map<String, Object> variables = null;
        for (Field f : model.fields()) {
            Object was = before.values().get(f.name());
            Object now = after.get(f.name());
            if (java.util.Objects.equals(was, now) || f.rules().isComputed()) {
                continue;
            }
            String path = "record." + f.name();
            if (f.rules().immutable() && was != null) {
                problems.add(new SchemaProblem(path, path + " cannot change once it is set"));
                continue;
            }
            String condition = f.rules().readOnlyWhen();
            if (!condition.isEmpty()) {
                if (variables == null) {
                    variables = new HashMap<>(Expressions.clock(clock.instant()));
                    variables.put("value", RecordValues.toExpressionValue(before.values(), codecs));
                    variables.put("phase", phase(schema, model, before.values()));
                }
                try {
                    if (Boolean.TRUE.equals(expressions.eval(condition, variables, schema))) {
                        problems.add(new SchemaProblem(path, path + " cannot change while " + condition));
                    }
                } catch (IllegalArgumentException e) {
                    if (!Expressions.missingValue(e)) {
                        problems.add(new SchemaProblem(path, path + " could not check '" + condition + "': "
                                                             + e.getMessage()));
                    }
                }
            }
        }
        if (!problems.isEmpty()) {
            throw new SchemaException(problems);
        }
    }

    /** No other record of the model has the same value in a unique field. */
    private void requireUnique(Model model, String id, Map<String, Object> values) {
        List<SchemaProblem> problems = new ArrayList<>();
        for (Field f : model.fields()) {
            Object v = values.get(f.name());
            if (!f.rules().unique() || v == null) {
                continue;
            }
            RecordQuery same = new RecordQuery(model.id(), List.of(new RecordQuery.Filter(f.name(), RecordQuery.Op.EQ, v)),
                                               List.of(), 0, 2);
            records.query(same).records().stream().filter(r -> !r.id().equals(id)).findFirst().ifPresent(other ->
                    problems.add(new SchemaProblem("record." + f.name(), "record." + f.name() + " '" + v
                                                                         + "' is already used by " + other.key())));
        }
        if (model.isEntity() && !model.equality().isEmpty()) {
            List<RecordQuery.Filter> same = new ArrayList<>();
            for (String name : model.equality()) {
                Object v = values.get(name);
                same.add(v == null ? new RecordQuery.Filter(name, RecordQuery.Op.ABSENT, null)
                                   : new RecordQuery.Filter(name, RecordQuery.Op.EQ, v));
            }
            records.query(new RecordQuery(model.id(), same, List.of(), 0, 2)).records().stream()
                    .filter(r -> !r.id().equals(id)).findFirst().ifPresent(other -> problems.add(new SchemaProblem(
                            "record", "record is the same " + model.displayName() + " as " + other.key()
                                      + " (equal " + String.join(", ", model.equality()) + ")")));
        }
        if (!problems.isEmpty()) {
            throw new SchemaException(SchemaException.Reason.ALREADY_EXISTS, problems.getFirst().path(),
                                      problems.getFirst().message());
        }
    }

    // --- reactions -----------------------------------------------------------------------------------------

    @Override
    public synchronized io.joshuasalcedo.schema.action.Reaction defineReaction(
            io.joshuasalcedo.schema.action.Reaction reaction) {
        List<SchemaProblem> problems = io.joshuasalcedo.schema.action.ReactionValidator.validate(
                reaction, models.schema(), actions::find);
        if (!problems.isEmpty()) {
            throw new SchemaException(problems);
        }
        reactions.save(reaction);
        return reaction;
    }

    @Override
    public synchronized void removeReaction(String name) {
        if (reactions.find(name).isEmpty()) {
            throw new SchemaException(SchemaException.Reason.NOT_FOUND, name, "reaction '" + name + "' was not found");
        }
        reactions.delete(name);
    }

    @Override
    public List<io.joshuasalcedo.schema.action.Reaction> reactions() {
        return reactions.findAll();
    }

    /** Tells the event port, then carries out the reactions that listen to the event. */
    private void publish(RecordEvent event) {
        events.publish(event);
        int depth = reactionDepth.get();
        if (depth >= io.joshuasalcedo.schema.action.Reaction.MAX_DEPTH) {
            events.publish(new RecordEvent("reaction.failed", "", event.before(), event.after(), List.of(
                    "reactions went " + depth + " deep at '" + event.name() + "'; stopped (a loop?)")));
            return;
        }
        for (io.joshuasalcedo.schema.action.Reaction reaction : reactions.findAll()) {
            if (!reaction.on().equals(event.name())) {
                continue;
            }
            reactionDepth.set(depth + 1);
            try {
                react(reaction, event);
            } catch (SchemaException | IllegalArgumentException e) {
                events.publish(new RecordEvent("reaction.failed", reaction.name(), event.before(), event.after(),
                                               List.of(reaction.name() + ": " + e.getMessage())));
            } finally {
                reactionDepth.set(depth);
            }
        }
    }

    private void react(io.joshuasalcedo.schema.action.Reaction reaction, RecordEvent event) {
        Record record = event.after() != null ? event.after() : event.before();
        Schema schema = models.schema();
        Map<String, Object> variables = new HashMap<>(Expressions.clock(clock.instant()));
        variables.put("event", event.name());
        variables.put("id", record == null ? "" : record.id());
        variables.put("before", expressionValues(event.before()));
        variables.put("after", expressionValues(event.after()));
        variables.put("record", expressionValues(record));
        if (!reaction.condition().isEmpty()
            && !Boolean.TRUE.equals(expressions.eval(reaction.condition(), variables, schema))) {
            return;
        }
        for (io.joshuasalcedo.schema.action.Reaction.Effect effect : reaction.effects()) {
            switch (effect) {
                case io.joshuasalcedo.schema.action.Reaction.Effect.Create c ->
                        create(c.model(), evalAll(c.values(), variables, schema));
                case io.joshuasalcedo.schema.action.Reaction.Effect.Update u ->
                        update(u.model(), text(u.id(), variables, schema), evalAll(u.changes(), variables, schema), 0);
                case io.joshuasalcedo.schema.action.Reaction.Effect.Delete d ->
                        delete(d.model(), text(d.id(), variables, schema));
                case io.joshuasalcedo.schema.action.Reaction.Effect.Run r ->
                        run(r.action(), r.id().isBlank() ? null : text(r.id(), variables, schema),
                            evalAll(r.input(), variables, schema));
                case io.joshuasalcedo.schema.action.Reaction.Effect.Emit e ->
                        publish(new RecordEvent(e.event(), reaction.name(), event.before(), event.after()));
            }
        }
    }

    private Map<String, Object> evalAll(Map<String, String> expressionsByField, Map<String, Object> variables,
                                        Schema schema) {
        Map<String, Object> out = new LinkedHashMap<>();
        expressionsByField.forEach((field, expression) -> {
            Object v = expressions.eval(expression, variables, schema);
            out.put(field, isNull(v) ? null : v);
        });
        return out;
    }

    private String text(String expression, Map<String, Object> variables, Schema schema) {
        Object v = expressions.eval(expression, variables, schema);
        if (isNull(v) || String.valueOf(v).isBlank()) {
            throw new IllegalArgumentException("'" + expression + "' gave no record ID");
        }
        return String.valueOf(v);
    }

    /** A record's values as expressions see them; an empty map for none. */
    private Object expressionValues(Record record) {
        return record == null ? Map.of() : RecordValues.toExpressionValue(record.values(), codecs);
    }

    // --- lifecycles ----------------------------------------------------------------------------------------

    @Override
    public synchronized Record transition(String modelId, String id, String transitionCode, Map<String, ?> changes,
                                          long expectedVersion) {
        Schema schema = models.schema();
        Model model = schema.requireModel(modelId);
        Field stateField = requireStateField(model);
        Lifecycle lifecycle = requireLifecycle(schema, stateField);
        Record before = records.find(modelId, id).orElseThrow(() -> recordNotFound(modelId, id));
        if (expectedVersion > 0 && expectedVersion != before.version()) {
            throw conflict(before);
        }
        Lifecycle.Transition move = lifecycle.transition(transitionCode).orElseThrow(
                () -> new SchemaException(SchemaException.Reason.NOT_FOUND, transitionCode,
                                          "'" + transitionCode + "' is not a transition of " + lifecycle.name()));
        String current = currentState(before, stateField, lifecycle);
        if (!move.startsFrom(current, lifecycle)) {
            throw new SchemaException(SchemaException.Reason.RULE_FAILED, before.key(),
                                      "'" + move.label() + "' cannot start from '" + stateLabel(lifecycle, current)
                                      + "'" + offered(lifecycle, current));
        }

        Map<String, Object> merged = new HashMap<>(before.values());
        Map<String, Object> input = new LinkedHashMap<>();
        if (changes != null) {
            changes.forEach((field, value) -> {
                if (field.equals(stateField.name())) {
                    return; // the transition decides the state
                }
                input.put(field, value);
                if (value == null) {
                    merged.remove(field);
                } else {
                    merged.put(field, value);
                }
            });
        }
        merged.put(stateField.name(), current);

        RecordValues.Result checked = RecordValues.convert(model, schema, merged, "record", clock.instant(), RecordValues.Extras.NONE, codecs);
        requireValid(checked);
        List<SchemaProblem> missing = new ArrayList<>();
        for (String required : move.required()) {
            if (!hasValue(checked.values().get(required))) {
                missing.add(new SchemaProblem("record." + required, "record." + required + " is required to '"
                                                                    + move.label() + "'"));
            }
        }
        if (!missing.isEmpty()) {
            throw new SchemaException(missing);
        }
        if (!move.condition().isBlank()) {
            Map<String, Object> linked = linked(model, checked.values(), EMPTY_INPUT, Map.of());
            Object ok = evaluate(move.condition(), checked.values(), input, linked, clock.instant(),
                                 "transitions[" + move.code() + "].condition");
            if (!Boolean.TRUE.equals(ok)) {
                throw new SchemaException(SchemaException.Reason.RULE_FAILED, "transitions[" + move.code() + "]",
                                          "'" + move.label() + "' is not allowed now: " + move.condition());
            }
        }

        merged.put(stateField.name(), move.to());
        Record after = store(model, schema, before, merged, true);
        List<String> warnings = lastWarnings;
        publish(new RecordEvent(model.id() + ".updated", move.code(), before, after, warnings));
        if (!move.event().isBlank()) {
            publish(new RecordEvent(move.event(), move.code(), before, after, warnings));
        }
        return after;
    }

    @Override
    public List<Lifecycle.Transition> transitions(String modelId, String id) {
        Schema schema = models.schema();
        Model model = schema.requireModel(modelId);
        Field stateField = model.fields().stream().filter(Field::isState).findFirst().orElse(null);
        if (stateField == null) {
            return List.of();
        }
        Lifecycle lifecycle = requireLifecycle(schema, stateField);
        Record record = records.find(modelId, id).orElseThrow(() -> recordNotFound(modelId, id));
        Map<String, Object> values = new HashMap<>(record.values());
        String current = currentState(record, stateField, lifecycle);
        values.put(stateField.name(), current);
        Instant now = clock.instant();
        Map<String, Object> linked = linked(model, values, EMPTY_INPUT, Map.of());
        List<Lifecycle.Transition> out = new ArrayList<>();
        for (Lifecycle.Transition move : lifecycle.transitionsFrom(current)) {
            if (move.condition().isBlank() || Boolean.TRUE.equals(
                    evaluate(move.condition(), values, Map.of(), linked, now,
                             "transitions[" + move.code() + "].condition"))) {
                out.add(move);
            }
        }
        return out;
    }

    private static final Model EMPTY_INPUT = Model.valueObject("Input").id("input").build();

    private static Field requireStateField(Model model) {
        return model.fields().stream().filter(Field::isState).findFirst().orElseThrow(
                () -> new SchemaException(SchemaException.Reason.INVALID, model.id(),
                                          model.displayName() + " has no lifecycle; give it a state field"));
    }

    private static Lifecycle requireLifecycle(Schema schema, Field stateField) {
        return schema.lifecycle(stateField.lifecycle()).orElseThrow(
                () -> new SchemaException(SchemaException.Reason.NOT_FOUND, stateField.lifecycle(),
                                          "lifecycle '" + stateField.lifecycle() + "' was not found"));
    }

    /** The record's state; a record stored before its model had a state field is in the initial state. */
    private static String currentState(Record record, Field stateField, Lifecycle lifecycle) {
        Object value = record == null ? null : record.values().get(stateField.name());
        return value instanceof String s && !s.isBlank() ? s : lifecycle.initialState().code();
    }

    private static String stateLabel(Lifecycle lifecycle, String code) {
        return lifecycle.state(code).map(Lifecycle.State::label).orElse(code);
    }

    private static String offered(Lifecycle lifecycle, String current) {
        List<String> labels = lifecycle.transitionsFrom(current).stream().map(Lifecycle.Transition::label).toList();
        return labels.isEmpty() ? "; nothing leaves it" : "; from there: " + String.join(", ", labels);
    }

    private static boolean hasValue(Object value) {
        return switch (value) {
            case null -> false;
            case String s -> !s.isBlank();
            case java.util.Collection<?> c -> !c.isEmpty();
            case Map<?, ?> m -> !m.isEmpty();
            default -> true;
        };
    }

    /**
     * Keeps the state field to its lifecycle: a new record starts in the initial state, the state changes only
     * through {@link #transition}, and a record in a RETIRED state no longer changes.
     */
    private Map<String, ?> guardState(Model model, Schema schema, Record before, Map<String, ?> values,
                                      boolean viaTransition) {
        Field stateField = model.fields().stream().filter(Field::isState).findFirst().orElse(null);
        if (stateField == null) {
            return values;
        }
        Lifecycle lifecycle = requireLifecycle(schema, stateField);
        String name = stateField.name();
        String current = before == null ? null : currentState(before, stateField, lifecycle);
        if (current != null && lifecycle.state(current).map(st -> st.phase() == Lifecycle.Phase.RETIRED)
                .orElse(false)) {
            throw new SchemaException(SchemaException.Reason.RULE_FAILED, before.key(),
                                      before.key() + " is " + stateLabel(lifecycle, current)
                                      + "; nothing about it changes any more");
        }
        if (viaTransition) {
            return values;
        }
        String start = current != null ? current : lifecycle.initialState().code();
        Object given = values.get(name);
        String wanted = given == null ? start : String.valueOf(given).strip();
        if (lifecycle.state(wanted).isEmpty()) {
            return values; // not a state at all: checking the values says so
        }
        if (!wanted.equals(start)) {
            String path = "record." + name;
            List<String> ways = lifecycle.transitionsFrom(start).stream().filter(t -> t.to().equals(wanted))
                    .map(t -> "'" + t.code() + "'").toList();
            throw new SchemaException(SchemaException.Reason.INVALID, path,
                                      before == null
                                      ? path + ": a new " + model.displayName() + " starts in '"
                                        + stateLabel(lifecycle, start) + "'"
                                      : path + " changes only through a transition"
                                        + (ways.isEmpty() ? "" : " (" + String.join(", ", ways) + ")"));
        }
        Map<String, Object> out = new LinkedHashMap<>(values);
        out.put(name, start);
        return out;
    }

    // --- files ---------------------------------------------------------------------------------------------

    @Override
    public io.joshuasalcedo.schema.file.FileRef upload(String name, String contentType, java.io.InputStream content) {
        if (name == null || name.isBlank()) {
            throw new SchemaException(SchemaException.Reason.INVALID, "file.name", "file.name is required");
        }
        java.io.InputStream limited = new java.io.FilterInputStream(content) {
            private long read;

            private void count(long n) {
                read += Math.max(0, n);
                if (read > maxFileBytes) {
                    throw new SchemaException(SchemaException.Reason.INVALID, "file",
                                              "file is larger than " + maxFileBytes + " bytes");
                }
            }

            @Override
            public int read() throws java.io.IOException {
                int b = super.read();
                count(b < 0 ? 0 : 1);
                return b;
            }

            @Override
            public int read(byte[] b, int off, int len) throws java.io.IOException {
                int n = super.read(b, off, len);
                count(n);
                return n;
            }
        };
        return files.put(name.strip(), contentType, limited);
    }

    @Override
    public Optional<java.io.InputStream> download(String location) {
        return files.open(location);
    }

    /**
     * Refuses values that point to files that are not stored: every {@code file} value, also inside value objects
     * (an {@code image}'s file) and lists.
     */
    private void requireFilesStored(Model model, Schema schema, Map<String, Object> values, String at) {
        List<SchemaProblem> missing = new ArrayList<>();
        collectFiles(model, schema, values, at, missing);
        if (!missing.isEmpty()) {
            throw new SchemaException(missing);
        }
    }

    private void collectFiles(Model model, Schema schema, Map<?, ?> values, String at, List<SchemaProblem> missing) {
        for (io.joshuasalcedo.schema.Field field : model.fields()) {
            if (field.type() != io.joshuasalcedo.schema.FieldType.MODEL || values.get(field.name()) == null) {
                continue;
            }
            Model declared = schema.model(field.model()).orElse(null);
            if (declared == null || declared.isEntity()) {
                continue;
            }
            Object value = values.get(field.name());
            List<?> items = value instanceof List<?> list ? list : List.of(value);
            for (int i = 0; i < items.size(); i++) {
                String path = at + "." + field.name() + (value instanceof List<?> ? "[" + i + "]" : "");
                if (!(items.get(i) instanceof Map<?, ?> nested)) {
                    continue;
                }
                Object type = nested.get(RecordValues.TYPE_KEY);
                Model target = type == null ? declared : schema.model(String.valueOf(type)).orElse(declared);
                if (target.id().equals("file")) {
                    Object location = nested.get("location");
                    if (location == null || !files.exists(String.valueOf(location))) {
                        missing.add(new SchemaProblem(path, path + " '" + nested.get("name")
                                                            + "' is not stored; upload it first"));
                    }
                } else {
                    collectFiles(target, schema, nested, path, missing);
                }
            }
        }
    }

    // --- internals -----------------------------------------------------------------------------------------

    /** Checks {@code values} against the model, then saves them as the next version of {@code before}. */
    private Record store(Model model, Schema schema, Record before, Map<String, ?> values, boolean viaTransition) {
        return store(model, schema, before, values, viaTransition, false);
    }

    /** As above; with {@code preview} everything is checked but nothing is saved. */
    private Record store(Model model, Schema schema, Record before, Map<String, ?> values, boolean viaTransition,
                         boolean preview) {
        if (!model.isEntity()) {
            throw new SchemaException(SchemaException.Reason.INVALID, model.id(),
                                      model.displayName() + " is a value object; it is stored inside entities, "
                                      + "not on its own");
        }
        values = guardState(model, schema, before, values, viaTransition);
        if (before == null) {
            values = withDefaults(model, schema, values);
        }
        Map<String, Object> raw = new HashMap<>(values);
        RecordValues.Result result = RecordValues.convert(
                model, schema, values, "record", clock.instant(),
                new RecordValues.Extras(linked(model, raw, EMPTY_INPUT, Map.of()), phase(schema, model, values)), codecs);
        requireValid(result);
        requireReferencesExist(result);
        requireFilesStored(model, schema, result.values(), "record");
        if (before != null) {
            requireChangesAllowed(model, schema, before, result.values());
        }

        String identity = RecordValues.identity(model, result.values());
        String id;
        if (before == null) {
            id = identity != null ? identity : UUID.randomUUID().toString();
        } else {
            id = before.id();
            if (identity != null && !identity.equals(before.id())) {
                throw new SchemaException(SchemaException.Reason.INVALID, "record",
                                          "identity fields of " + before.key() + " cannot change");
            }
        }
        requireUnique(model, id, result.values());
        Record record = new Record(model.id(), id, result.values(), before == null ? 1 : before.version() + 1);
        lastWarnings = result.warnings().stream().map(SchemaProblem::message).toList();
        if (preview) {
            return record;
        }
        if (!records.save(record)) {
            if (before == null) {
                throw new SchemaException(SchemaException.Reason.ALREADY_EXISTS, record.key(),
                                          record.key() + " already exists");
            }
            throw conflict(before);
        }
        return record;
    }

    /**
     * The records an action points to, by the field that points (the record's fields, then the input's, so a new
     * plan in the input wins over the record's old one): {@code linked.plan} is the plan's values.
     */
    private Map<String, Object> linked(Model model, Map<String, Object> record, Model inputModel,
                                       Map<String, Object> input) {
        Map<String, Object> linked = new HashMap<>();
        for (var source : List.of(Map.entry(model, record), Map.entry(inputModel, input))) {
            for (Field field : source.getKey().fields()) {
                Object id = source.getValue().get(field.name());
                if (field.type() == FieldType.MODEL && id instanceof String text && !text.isBlank()) {
                    findAny(models.schema(), field.model(), text).ifPresent(r -> linked.put(field.name(), r.values()));
                }
            }
        }
        return linked;
    }

    private Object evaluate(String expression, Map<String, Object> record, Map<String, Object> input,
                            Map<String, Object> linked, Instant now, String at) {
        Map<String, Object> variables = new HashMap<>();
        variables.put("record", RecordValues.toExpressionValue(record, codecs));
        variables.put("input", RecordValues.toExpressionValue(input, codecs));
        variables.put("linked", RecordValues.toExpressionValue(linked, codecs));
        variables.putAll(Expressions.clock(now));
        try {
            return expressions.eval(expression, variables, models.schema());
        } catch (IllegalArgumentException e) {
            throw new SchemaException(SchemaException.Reason.INVALID, at,
                                      at + " could not be evaluated: " + e.getMessage());
        }
    }

    /** CEL's null is its own type; treat it (and Java null) as "no value". */
    private static boolean isNull(Object value) {
        return value == null || value.getClass().getSimpleName().equals("NullValue");
    }

    private void requireValid(RecordValues.Result result) {
        if (!result.valid()) {
            throw new SchemaException(result.problems());
        }
    }

    private void requireReferencesExist(RecordValues.Result result) {
        List<SchemaProblem> missing = new ArrayList<>();
        Schema schema = models.schema();
        for (Map.Entry<String, String> ref : result.references()) {
            if (findAny(schema, ref.getKey(), ref.getValue()).isEmpty()) {
                String key = ref.getKey() + "/" + ref.getValue();
                missing.add(new SchemaProblem(key, key + " does not exist"));
            }
        }
        if (!missing.isEmpty()) {
            throw new SchemaException(missing);
        }
    }

    /**
     * The keys of records that refer to {@code model/id}. Reads every record of every entity model, which is fine
     * in memory; a database adapter with many records should index references instead.
     */
    private List<String> referrers(Schema schema, String model, String id) {
        List<String> out = new ArrayList<>();
        for (Model candidate : schema.models()) {
            if (!candidate.isEntity()) {
                continue;
            }
            for (Record record : records.findAll(candidate.id())) {
                RecordValues.Result r = RecordValues.convert(candidate, schema, record.values(), "record", clock.instant(), RecordValues.Extras.NONE, codecs);
                if (r.references().stream().anyMatch(ref -> ref.getValue().equals(id)
                                                             && schema.isA(model, ref.getKey()))) {
                    out.add(record.key());
                }
            }
        }
        return out;
    }

    /** The record with this ID in the model or in one that extends it: where a field holding the model points. */
    private Optional<Record> findAny(Schema schema, String model, String id) {
        for (String candidate : schema.descendants(model).isEmpty() ? List.of(model) : schema.descendants(model)) {
            Optional<Record> found = records.find(candidate, id);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    private static SchemaException recordNotFound(String model, String id) {
        return new SchemaException(SchemaException.Reason.NOT_FOUND, model + "/" + id,
                                   model + "/" + id + " was not found");
    }

    private static SchemaException conflict(Record read) {
        return new SchemaException(SchemaException.Reason.CONFLICT, read.key(),
                                   read.key() + " changed since version " + read.version() + "; read it again");
    }

    /**
     * The models as the engine exposes them: deleting a model is also refused while records or actions use it,
     * and an entity with records cannot become a value object.
     */
    private final class GuardedModels implements ModelDesign {

        @Override
        public Model createModel(Model model) {
            return models.createModel(model);
        }

        @Override
        public List<Model> createModels(List<Model> list) {
            return models.createModels(list);
        }

        @Override
        public Model updateModel(Model model) {
            synchronized (Engine.this) {
                if (model.isValueObject() && !records.findAll(model.id()).isEmpty()) {
                    throw new SchemaException(SchemaException.Reason.IN_USE, model.id(),
                                              "'" + model.id() + "' has records; it cannot become a value object");
                }
                return models.updateModel(model);
            }
        }

        @Override
        public void deleteModel(String id) {
            synchronized (Engine.this) {
                if (!records.findAll(id).isEmpty()) {
                    throw new SchemaException(SchemaException.Reason.IN_USE, id,
                                              "model '" + id + "' still has records; delete them first");
                }
                List<String> usedBy = actions.findAll().stream().filter(a -> a.model().equals(id))
                        .map(Action::name).toList();
                if (!usedBy.isEmpty()) {
                    throw new SchemaException(SchemaException.Reason.IN_USE, id,
                                              "model '" + id + "' is used by actions " + String.join(", ", usedBy));
                }
                models.deleteModel(id);
            }
        }

        @Override
        public Optional<Model> getModel(String id) {
            return models.getModel(id);
        }

        @Override
        public List<Model> listModels() {
            return models.listModels();
        }

        @Override
        public Schema schema() {
            return models.schema();
        }

        @Override
        public List<SchemaProblem> check(Model model) {
            return models.check(model);
        }

        @Override
        public List<Finding> analyze() {
            return models.analyze();
        }

        @Override
        public io.joshuasalcedo.schema.Taxonomy saveTaxonomy(io.joshuasalcedo.schema.Taxonomy taxonomy) {
            return models.saveTaxonomy(taxonomy);
        }

        @Override
        public void deleteTaxonomy(String id) {
            models.deleteTaxonomy(id);
        }

        @Override
        public Optional<io.joshuasalcedo.schema.Taxonomy> getTaxonomy(String id) {
            return models.getTaxonomy(id);
        }

        @Override
        public List<io.joshuasalcedo.schema.Taxonomy> listTaxonomies() {
            return models.listTaxonomies();
        }

        @Override
        public io.joshuasalcedo.schema.action.DecisionTable saveDecision(io.joshuasalcedo.schema.action.DecisionTable decision) {
            return models.saveDecision(decision);
        }

        @Override
        public void deleteDecision(String id) {
            models.deleteDecision(id);
        }

        @Override
        public Optional<io.joshuasalcedo.schema.action.DecisionTable> getDecision(String id) {
            return models.getDecision(id);
        }

        @Override
        public List<io.joshuasalcedo.schema.action.DecisionTable> listDecisions() {
            return models.listDecisions();
        }

        @Override
        public io.joshuasalcedo.schema.Lifecycle saveLifecycle(io.joshuasalcedo.schema.Lifecycle lifecycle) {
            synchronized (Engine.this) {
                // a state may only go away once no record is in it
                List<SchemaProblem> stranded = new ArrayList<>();
                for (Model model : models.schema().models()) {
                    for (Field field : model.fields()) {
                        if (!field.lifecycle().equals(lifecycle.id())) {
                            continue;
                        }
                        for (Record record : records.findAll(model.id())) {
                            Object state = record.values().get(field.name());
                            if (state instanceof String code && lifecycle.state(code).isEmpty()) {
                                stranded.add(new SchemaProblem(record.key(), record.key() + " is in '" + code
                                                               + "', which the new lifecycle no longer has"));
                            }
                        }
                    }
                }
                if (!stranded.isEmpty()) {
                    throw new SchemaException(SchemaException.Reason.IN_USE, lifecycle.id(),
                                              stranded.size() + " record(s) are in states the new lifecycle "
                                              + "removes; move them first: " + stranded.getFirst().message());
                }
                return models.saveLifecycle(lifecycle);
            }
        }

        @Override
        public void deleteLifecycle(String id) {
            models.deleteLifecycle(id);
        }

        @Override
        public Optional<io.joshuasalcedo.schema.Lifecycle> getLifecycle(String id) {
            return models.getLifecycle(id);
        }

        @Override
        public List<io.joshuasalcedo.schema.Lifecycle> listLifecycles() {
            return models.listLifecycles();
        }
    }

    /** Configures an {@link Engine}: which adapter backs each port, and which handlers actions can call. */
    public static final class Builder {
        private ModelDesign models;
        private RecordRepository records = new InMemoryRecordRepository();
        private ActionRepository actions = new InMemoryActionRepository();
        private io.joshuasalcedo.schema.port.out.ReactionRepository reactions =
                new io.joshuasalcedo.schema.adapter.InMemoryReactionRepository();
        private RecordEvents events = RecordEvents.none();
        private io.joshuasalcedo.schema.port.out.FileStore files = new io.joshuasalcedo.schema.adapter.InMemoryFileStore();
        private long maxFileBytes = 25L * 1024 * 1024;
        private final Map<String, ActionHandler> handlers = new HashMap<>();
        private Clock clock = Clock.systemUTC();
        private io.joshuasalcedo.schema.record.FieldCodecs codecs = io.joshuasalcedo.schema.record.FieldCodecs.NONE;

        /** Registers the opt-in typed field codecs used by this engine. */
        public Builder fieldCodecs(io.joshuasalcedo.schema.record.FieldCodecs codecs) {
            this.codecs = java.util.Objects.requireNonNull(codecs);
            return this;
        }
        private io.joshuasalcedo.schema.port.out.ModelAssistant assistant =
                io.joshuasalcedo.schema.port.out.ModelAssistant.none();

        private Builder() {
        }

        /**
         * Sets where models live.
         *
         * @param models the model use cases, e.g. a {@link ModelService} over a database repository;
         *               {@link ModelService#inMemory()} by default
         * @return this builder
         */
        public Builder models(ModelDesign models) {
            this.models = models;
            return this;
        }

        /**
         * Sets where records live.
         *
         * @param records the repository; in memory by default
         * @return this builder
         */
        public Builder records(RecordRepository records) {
            this.records = records;
            return this;
        }

        /**
         * Sets where action definitions live.
         *
         * @param actions the repository; in memory by default
         * @return this builder
         */
        public Builder actions(ActionRepository actions) {
            this.actions = actions;
            return this;
        }

        /**
         * Sets where reaction definitions live.
         *
         * @param reactions the repository; in memory by default
         * @return this builder
         */
        public Builder reactions(io.joshuasalcedo.schema.port.out.ReactionRepository reactions) {
            this.reactions = Objects.requireNonNull(reactions, "reactions");
            return this;
        }

        /**
         * Sets where file bytes live.
         *
         * @param files the store; in memory by default
         * @return this builder
         */
        public Builder files(io.joshuasalcedo.schema.port.out.FileStore files) {
            this.files = files;
            return this;
        }

        /**
         * Sets the largest file {@link Engine#upload} accepts.
         *
         * @param maxBytes the limit in bytes; 25 MB by default
         * @return this builder
         */
        public Builder maxFileBytes(long maxBytes) {
            this.maxFileBytes = maxBytes;
            return this;
        }

        /**
         * Sets who is told about saved changes.
         *
         * @param events the publisher; {@link RecordEvents#none()} by default
         * @return this builder
         */
        public Builder events(RecordEvents events) {
            this.events = events;
            return this;
        }

        /**
         * Registers Java code that actions can call by name with a {@code call} step. Handlers are fixed when the
         * engine is built; an action naming an unknown handler is refused when it is defined.
         *
         * @param name    the name actions use, e.g. {@code billing.refund}; registering a name again replaces it
         * @param handler the code
         * @return this builder
         */
        public Builder handler(String name, ActionHandler handler) {
            handlers.put(Objects.requireNonNull(name), Objects.requireNonNull(handler));
            return this;
        }

        /**
         * Sets the clock for {@code now} in expressions and {@link ActionContext#now()}, e.g. a fixed clock in tests.
         *
         * @param clock the clock; the system UTC clock by default
         * @return this builder
         */
        public Builder clock(Clock clock) {
            this.clock = clock;
            return this;
        }

        /**
         * Sets the AI that helps design models (see {@link Engine#assistance()}).
         *
         * @param assistant the assistant; {@link io.joshuasalcedo.schema.port.out.ModelAssistant#none()} by default
         * @return this builder
         */
        public Builder assistant(io.joshuasalcedo.schema.port.out.ModelAssistant assistant) {
            this.assistant = Objects.requireNonNull(assistant, "assistant");
            return this;
        }

        /**
         * Makes the engine.
         *
         * @return a ready engine; models, actions and records already in the repositories are live
         */
        public Engine build() {
            if (models == null) {
                models = ModelService.inMemory();
            }
            return new Engine(this);
        }
    }
}

package io.joshuasalcedo.schema.generator.openapi;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.FieldType;
import io.joshuasalcedo.schema.Ids;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.generator.Imported;
import io.joshuasalcedo.schema.generator.Names;
import io.joshuasalcedo.schema.generator.SchemaReader;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;

/**
 * Reads OpenAPI 3.0 and 3.1 (YAML or JSON) into models and actions.
 * <ul>
 *     <li>Every schema in {@code components.schemas} that is an object becomes a model: an entity when it (or a
 *     parent) has an {@code id} property, which becomes its identity, otherwise a value object; or as its
 *     {@code x-kind} says ({@code entity}, {@code value-object}).</li>
 *     <li>{@code allOf} with {@code $ref}s makes the model extend those schemas; the inline parts add its own fields.</li>
 *     <li>Properties: string formats {@code date}, {@code date-time}, {@code time}, {@code duration}, {@code uuid},
 *     {@code email}, {@code uri}/{@code url}, {@code phone}; {@code enum} as a CHOICE; integer, number, boolean;
 *     {@code $ref} as a MODEL field; arrays as repeated fields; inline objects, maps and {@code oneOf}/{@code anyOf}
 *     as JSON. {@code required}, {@code pattern}, {@code minLength}/{@code maxLength},
 *     {@code minimum}/{@code maximum} and descriptions carry over. {@code x-invariants} ({@code expression},
 *     {@code message}) become invariants.</li>
 *     <li>Behaviour: an operation on a command path ({@code POST /orders/{id}/cancel}) or marked
 *     {@code x-action: true} becomes an action on the collection's model, named by its {@code operationId}, with
 *     the request body's properties as input; {@code x-rules} ({@code expression}, {@code message}) and
 *     {@code x-steps} ({@code set}+{@code to}, {@code call}, {@code emit}) give it rules and steps. Plain CRUD paths
 *     are what the engine already does and are not actions.</li>
 * </ul>
 */
public final class OpenApiReader implements SchemaReader {

    private static final Pattern COMMAND = Pattern.compile("/([^/{}]+)/\\{[^}]+}/([^/{}]+)/?");
    private static final Pattern CREATE_COMMAND = Pattern.compile("/([^/{}]+)/([^/{}]+)/?");
    private static final String REF = "#/components/schemas/";

    @Override
    public String format() {
        return "openapi";
    }

    @Override
    public Imported read(String source) {
        ParseOptions options = new ParseOptions();
        options.setResolve(false);
        SwaggerParseResult result = new OpenAPIV3Parser().readContents(source, null, options);
        OpenAPI api = result.getOpenAPI();
        if (api == null) {
            throw new IllegalArgumentException("not an OpenAPI document: " + String.join("; ", result.getMessages()));
        }
        List<String> warnings = new ArrayList<>(result.getMessages() == null ? List.of() : result.getMessages());
        Map<String, Schema<?>> schemas = new LinkedHashMap<>();
        if (api.getComponents() != null && api.getComponents().getSchemas() != null) {
            api.getComponents().getSchemas().forEach((name, s) -> schemas.put(name, s));
        }
        Context context = new Context(schemas, warnings);

        List<Model> models = new ArrayList<>();
        for (Map.Entry<String, Schema<?>> e : schemas.entrySet()) {
            if (context.isObject(e.getValue())) {
                models.add(model(e.getKey(), e.getValue(), context));
            } else {
                warnings.add("components.schemas." + e.getKey() + ": not an object; fields that point to it get its type");
            }
        }
        List<Action> actions = new ArrayList<>();
        if (api.getPaths() != null) {
            api.getPaths().forEach((path, item) -> actions(path, item, models, context, actions));
        }
        return new Imported(models, actions, warnings);
    }

    // ---------- models ----------

    private Model model(String name, Schema<?> schema, Context c) {
        Model.Builder model = c.isEntity(name) ? Model.entity(name) : Model.valueObject(name);
        model.id(Ids.fromDisplayName(name));
        if (schema.getDescription() != null) {
            model.description(schema.getDescription());
        }
        Map<String, Schema<?>> own = new LinkedHashMap<>();
        List<String> required = new ArrayList<>(nonNull(schema.getRequired()));
        if (schema.getAllOf() != null) {
            for (Schema<?> part : schema.getAllOf()) {
                if (part.get$ref() != null) {
                    model.parent(Ids.fromDisplayName(refName(part.get$ref())));
                } else {
                    own.putAll(properties(part));
                    required.addAll(nonNull(part.getRequired()));
                }
            }
        }
        own.putAll(properties(schema));
        for (Map.Entry<String, Schema<?>> p : own.entrySet()) {
            String at = "components.schemas." + name + ".properties." + p.getKey();
            Field.Builder field = field(fieldName(p.getKey(), at, c), p.getValue(), at, c);
            if (required.contains(p.getKey())) {
                field.required();
            }
            rules(field, p.getValue().getExtensions());
            boolean marked = p.getValue().getExtensions() != null
                             && Boolean.TRUE.equals(p.getValue().getExtensions().get("x-identity"));
            if (marked || p.getKey().equals("id") && c.isEntity(name) && !hasMarkedIdentity(own)) {
                field.identity().required();
            }
            model.field(field);
        }
        for (Map<String, Object> inv : listOfMaps(schema.getExtensions(), "x-invariants")) {
            io.joshuasalcedo.schema.Invariant i = io.joshuasalcedo.schema.Invariant.of(
                    String.valueOf(inv.get("expression")), (String) inv.get("message"));
            if (inv.get("when") != null) {
                i = i.when(String.valueOf(inv.get("when")));
            }
            if ("warning".equals(inv.get("severity"))) {
                i = i.asWarning();
            }
            model.invariant(i);
        }
        if (schema.getExtensions() != null && schema.getExtensions().get("x-equal-by") instanceof List<?> eq) {
            model.equalBy(eq.stream().map(String::valueOf).toArray(String[]::new));
        }
        return model.build();
    }

    private Field.Builder field(String name, Schema<?> s, String at, Context c) {
        if (s.get$ref() != null) {
            String target = refName(s.get$ref());
            Schema<?> resolved = c.schemas.get(target);
            if (resolved != null && !c.isObject(resolved)) {
                return field(name, resolved, at, c).description(describe(s, resolved));
            }
            return Field.model(name, Ids.fromDisplayName(target)).description(describe(s, null));
        }
        if (s.getExtensions() != null
            && s.getExtensions().get(io.joshuasalcedo.schema.generator.SchemaWriter.FIELD_CODEC_EXTENSION)
                    instanceof String codec && !codec.isBlank()) {
            return Field.typed(name, codec).description(describe(s, null));
        }
        String type = c.type(s);
        if ("array".equals(type)) {
            Schema<?> items = s.getItems();
            Field.Builder item = items == null ? Field.json(name) : field(name, items, at + ".items", c);
            return item.repeated().description(describe(s, null));
        }
        if (s.getEnum() != null && !s.getEnum().isEmpty()) {
            return Field.choice(name, s.getEnum().stream().map(String::valueOf).toArray(String[]::new))
                    .description(describe(s, null));
        }
        Field.Builder field;
        if (type == null || "object".equals(type) || s.getOneOf() != null || s.getAnyOf() != null) {
            if (s.getOneOf() != null || s.getAnyOf() != null) {
                c.warnings.add(at + ": oneOf/anyOf is read as JSON");
            }
            field = Field.json(name);
        } else {
            field = switch (type) {
                case "integer" -> Field.integer(name);
                case "number" -> Field.decimal(name);
                case "boolean" -> Field.bool(name);
                default -> text(name, s);
            };
        }
        if (s.getMinimum() != null) {
            field.min(s.getMinimum().toPlainString());
        }
        if (s.getMaximum() != null) {
            field.max(s.getMaximum().toPlainString());
        }
        return field.description(describe(s, null));
    }

    /** The rules the writer put in extensions. */
    private static void rules(Field.Builder field, Map<String, Object> ext) {
        if (ext == null) {
            return;
        }
        if (ext.get("x-computed") != null) {
            field.computed(String.valueOf(ext.get("x-computed")));
        }
        if (ext.get("x-required-when") != null) {
            field.requiredWhen(String.valueOf(ext.get("x-required-when")));
        }
        if (ext.get("x-read-only-when") != null) {
            field.readOnlyWhen(String.valueOf(ext.get("x-read-only-when")));
        }
        if (Boolean.TRUE.equals(ext.get("x-unique"))) {
            field.unique();
        }
        if (Boolean.TRUE.equals(ext.get("x-immutable"))) {
            field.immutable();
        }
        if (ext.get("x-default") != null) {
            field.defaultValue(String.valueOf(ext.get("x-default")));
        }
    }

    private static boolean hasMarkedIdentity(Map<String, Schema<?>> properties) {
        return properties.values().stream().anyMatch(
                s -> s.getExtensions() != null && Boolean.TRUE.equals(s.getExtensions().get("x-identity")));
    }

    private static Field.Builder text(String name, Schema<?> s) {
        String format = s.getFormat() == null ? "" : s.getFormat().toLowerCase(Locale.ROOT);
        Field.Builder f = switch (format) {
            case "date" -> Field.date(name);
            case "date-time" -> Field.timestamp(name);
            case "time" -> Field.time(name);
            case "duration" -> Field.duration(name);
            case "uuid" -> Field.uuid(name);
            case "email" -> Field.email(name);
            case "uri", "url", "iri" -> Field.url(name);
            case "phone", "tel" -> Field.phone(name);
            default -> Field.text(name);
        };
        if (f.build().type() == FieldType.TEXT) {
            if (s.getPattern() != null) {
                f.pattern(s.getPattern());
            }
            if (s.getMinLength() != null) {
                f.minLength(s.getMinLength());
            }
            if (s.getMaxLength() != null) {
                f.maxLength(s.getMaxLength());
            }
        }
        return f;
    }

    // ---------- actions ----------

    private void actions(String path, PathItem item, List<Model> models, Context c, List<Action> out) {
        Map<String, Operation> ops = new LinkedHashMap<>();
        put(ops, "post", item.getPost());
        put(ops, "put", item.getPut());
        put(ops, "patch", item.getPatch());
        put(ops, "delete", item.getDelete());
        for (Map.Entry<String, Operation> e : ops.entrySet()) {
            Operation op = e.getValue();
            Map<String, Object> ext = op.getExtensions() == null ? Map.of() : op.getExtensions();
            Matcher command = COMMAND.matcher(path);
            Matcher create = CREATE_COMMAND.matcher(path);
            boolean marked = Boolean.TRUE.equals(ext.get("x-action"));
            String collection;
            String verb;
            Action.Target target;
            if (command.matches()) {
                collection = command.group(1);
                verb = command.group(2);
                target = Action.Target.EXISTING;
            } else if (marked && create.matches()) {
                collection = create.group(1);
                verb = create.group(2);
                target = Action.Target.NEW;
            } else {
                continue; // CRUD
            }
            String at = "paths." + path + "." + e.getKey();
            String modelId = ext.get("x-model") != null ? String.valueOf(ext.get("x-model")) : modelFor(collection, models);
            if (modelId == null) {
                c.warnings.add(at + ": no model matches '" + collection + "'; give x-model");
                continue;
            }
            String name = op.getOperationId() != null ? op.getOperationId() : Names.pascal(verb);
            Action.Builder action = Action.named(name);
            action = target == Action.Target.NEW ? action.creates(modelId) : action.on(modelId);
            String description = op.getSummary() != null ? op.getSummary() : op.getDescription();
            if (description != null) {
                action.description(description);
            }
            Schema<?> body = body(op);
            if (body != null) {
                Schema<?> resolved = body.get$ref() != null ? c.schemas.get(refName(body.get$ref())) : body;
                if (resolved != null) {
                    List<String> required = nonNull(resolved.getRequired());
                    for (Map.Entry<String, Schema<?>> p : properties(resolved).entrySet()) {
                        Field.Builder f = field(fieldName(p.getKey(), at, c), p.getValue(), at + ".body." + p.getKey(), c);
                        action.input(required.contains(p.getKey()) ? f.required() : f);
                    }
                }
            }
            for (Map<String, Object> rule : listOfMaps(ext, "x-rules")) {
                action.require(String.valueOf(rule.get("expression")), (String) rule.get("message"));
            }
            for (Map<String, Object> step : listOfMaps(ext, "x-steps")) {
                if (step.containsKey("set")) {
                    action.set(String.valueOf(step.get("set")), String.valueOf(step.get("to")));
                } else if (step.containsKey("call")) {
                    action.call(String.valueOf(step.get("call")));
                } else if (step.containsKey("emit")) {
                    action.emit(String.valueOf(step.get("emit")));
                } else {
                    c.warnings.add(at + ".x-steps: a step needs set+to, call or emit: " + step);
                }
            }
            out.add(action.build());
        }
    }

    private static String modelFor(String collection, List<Model> models) {
        String wanted = Ids.fromDisplayName(Names.singular(Names.snake(collection)));
        String plain = Ids.fromDisplayName(Names.snake(collection));
        return models.stream().map(Model::id).filter(id -> id.equals(wanted) || id.equals(plain)).findFirst()
                .orElse(null);
    }

    private static Schema<?> body(Operation op) {
        if (op.getRequestBody() == null || op.getRequestBody().getContent() == null) {
            return null;
        }
        MediaType json = op.getRequestBody().getContent().get("application/json");
        if (json == null && !op.getRequestBody().getContent().isEmpty()) {
            json = op.getRequestBody().getContent().values().iterator().next();
        }
        return json == null ? null : json.getSchema();
    }

    // ---------- helpers ----------

    private static void put(Map<String, Operation> ops, String method, Operation op) {
        if (op != null) {
            ops.put(method, op);
        }
    }

    private static String fieldName(String property, String at, Context c) {
        if (property.matches("[A-Za-z][A-Za-z0-9_]{0,63}")) {
            return property;
        }
        String name = Names.camel(property);
        c.warnings.add(at + ": '" + property + "' is not a field name; read as '" + name + "'");
        return name;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Map<String, Schema<?>> properties(Schema<?> s) {
        return s.getProperties() == null ? Map.of() : (Map) s.getProperties();
    }

    private static String describe(Schema<?> s, Schema<?> fallback) {
        if (s.getDescription() != null) {
            return s.getDescription();
        }
        return fallback != null && fallback.getDescription() != null ? fallback.getDescription() : "";
    }

    private static String refName(String ref) {
        return ref.startsWith(REF) ? ref.substring(REF.length()) : ref.substring(ref.lastIndexOf('/') + 1);
    }

    private static List<String> nonNull(List<String> list) {
        return list == null ? List.of() : list;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOfMaps(Map<String, Object> ext, String key) {
        if (ext == null || !(ext.get(key) instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(Map.class::isInstance).map(m -> (Map<String, Object>) m).toList();
    }

    /** The schemas and the warnings, and the questions about schemas that need both. */
    private static final class Context {
        final Map<String, Schema<?>> schemas;
        final List<String> warnings;
        private final Map<String, Boolean> entity = new HashMap<>();

        Context(Map<String, Schema<?>> schemas, List<String> warnings) {
            this.schemas = schemas;
            this.warnings = warnings;
        }

        String type(Schema<?> s) {
            if (s.getType() != null) {
                return s.getType();
            }
            if (s.getTypes() != null) {
                return s.getTypes().stream().filter(t -> !Objects.equals(t, "null")).findFirst().orElse(null);
            }
            if (s.getProperties() != null || s.getAllOf() != null) {
                return "object";
            }
            return null;
        }

        boolean isObject(Schema<?> s) {
            return "object".equals(type(s)) && s.getAdditionalProperties() == null
                   || s.getAllOf() != null && !s.getAllOf().isEmpty();
        }

        boolean isEntity(String name) {
            Boolean known = entity.get(name);
            if (known != null) {
                return known;
            }
            entity.put(name, false); // guards a loop of allOf
            Schema<?> s = schemas.get(name);
            boolean result = false;
            if (s != null) {
                Object kind = s.getExtensions() == null ? null : s.getExtensions().get("x-kind");
                if (kind != null) {
                    result = "entity".equals(String.valueOf(kind));
                } else {
                    result = properties(s).containsKey("id");
                    for (Schema<?> part : s.getAllOf() == null ? List.<Schema>of() : s.getAllOf()) {
                        result |= part.get$ref() != null ? isEntity(refName(part.get$ref()))
                                                         : properties(part).containsKey("id");
                    }
                }
            }
            entity.put(name, result);
            return result;
        }
    }

    @SuppressWarnings("unused")
    private static BigDecimal decimal(Object o) {
        return o == null ? null : new BigDecimal(o.toString());
    }
}

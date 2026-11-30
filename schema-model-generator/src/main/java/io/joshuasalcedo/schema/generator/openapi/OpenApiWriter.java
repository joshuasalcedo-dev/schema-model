package io.joshuasalcedo.schema.generator.openapi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.Invariant;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.action.Rule;
import io.joshuasalcedo.schema.action.Step;
import io.joshuasalcedo.schema.generator.Names;
import io.joshuasalcedo.schema.generator.SchemaWriter;
import io.swagger.v3.core.util.Yaml;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;

/**
 * Writes an OpenAPI 3.0 document ({@code openapi.yaml}): every model as a schema (parents through {@code allOf},
 * invariants as {@code x-invariants}), the usual paths for each entity (list, create, read, change, delete), and a
 * command path per action ({@code POST /orders/{id}/cancel}) with its input as the body and its rules and steps as
 * {@code x-rules} and {@code x-steps}. {@link OpenApiReader} reads all of it back.
 */
public final class OpenApiWriter implements SchemaWriter {

    private final String title;
    private final String version;

    /** A document titled "API", version 1.0.0. */
    public OpenApiWriter() {
        this("API", "1.0.0");
    }

    /**
     * A document with a title and version.
     *
     * @param title   {@code info.title}
     * @param version {@code info.version}
     */
    public OpenApiWriter(String title, String version) {
        this.title = title;
        this.version = version;
    }

    @Override
    public String format() {
        return "openapi";
    }

    @Override
    public Map<String, String> write(Schema schema, List<Action> actions) {
        OpenAPI api = new OpenAPI().openapi("3.0.3").info(new Info().title(title).version(version));
        Components components = new Components();
        for (Model model : schema.declaredModels()) {
            components.addSchemas(model.displayName(), modelSchema(model, schema));
        }
        api.components(components);

        Paths paths = new Paths();
        for (Model model : schema.declaredModels()) {
            if (model.isEntity()) {
                crud(model, paths);
            }
        }
        for (Action action : actions) {
            command(action, schema, paths);
        }
        api.paths(paths);
        try {
            return Map.of("openapi.yaml", Yaml.pretty().writeValueAsString(api));
        } catch (Exception e) {
            throw new IllegalStateException("could not write OpenAPI: " + e.getMessage(), e);
        }
    }

    private io.swagger.v3.oas.models.media.Schema<?> modelSchema(Model model, Schema schema) {
        ObjectSchema own = new ObjectSchema();
        List<String> required = new ArrayList<>();
        for (Field f : model.fields()) {
            io.swagger.v3.oas.models.media.Schema<?> p = property(f, schema);
            if (f.identity()) {
                p.addExtension("x-identity", true);
            }
            rules(f, p);
            own.addProperty(f.name(), p);
            if (f.required()) {
                required.add(f.name());
            }
        }
        if (!required.isEmpty()) {
            own.setRequired(required);
        }
        io.swagger.v3.oas.models.media.Schema<?> out = own;
        if (!model.parents().isEmpty()) {
            ComposedSchema composed = new ComposedSchema();
            for (String parent : model.parents()) {
                composed.addAllOfItem(ref(schema, parent));
            }
            composed.addAllOfItem(own);
            out = composed;
        }
        if (!model.description().isEmpty()) {
            out.setDescription(model.description());
        }
        out.addExtension("x-kind", model.isEntity() ? "entity" : "value-object");
        if (!model.equality().isEmpty()) {
            out.addExtension("x-equal-by", model.equality());
        }
        if (!model.invariants().isEmpty()) {
            List<Map<String, String>> invariants = new ArrayList<>();
            for (Invariant i : model.invariants()) {
                Map<String, String> inv = new LinkedHashMap<>();
                inv.put("expression", i.expression());
                inv.put("message", i.message());
                if (!i.when().isEmpty()) {
                    inv.put("when", i.when());
                }
                if (i.isWarning()) {
                    inv.put("severity", "warning");
                }
                invariants.add(inv);
            }
            out.addExtension("x-invariants", invariants);
        }
        return out;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private io.swagger.v3.oas.models.media.Schema<?> property(Field f, Schema schema) {
        io.swagger.v3.oas.models.media.Schema s = new io.swagger.v3.oas.models.media.Schema();
        if (!f.codec().isEmpty()) {
            s.addExtension(FIELD_CODEC_EXTENSION, f.codec());
        }
        switch (f.type()) {
            case TEXT -> {
                s.setType("string");
                if (!f.pattern().isEmpty()) {
                    s.setPattern(f.pattern());
                }
                if (f.minLength() != null) {
                    s.setMinLength(f.minLength());
                }
                if (f.maxLength() != null) {
                    s.setMaxLength(f.maxLength());
                }
                schema.lifecycle(f.lifecycle()).ifPresent(l -> {
                    s.setEnum(new ArrayList<>(l.states().stream().map(st -> st.code()).toList()));
                    s.addExtension("x-lifecycle", l.id());
                });
                if (f.isCategory()) {
                    s.addExtension("x-taxonomy", f.taxonomy());
                }
            }
            case INTEGER -> s.setType("integer");
            case DECIMAL -> s.setType("number");
            case BOOLEAN -> s.setType("boolean");
            case DATE -> string(s, "date");
            case TIMESTAMP -> string(s, "date-time");
            case TIME -> string(s, "time");
            case DURATION -> string(s, "duration");
            case UUID -> string(s, "uuid");
            case URL -> string(s, "uri");
            case EMAIL -> string(s, "email");
            case PHONE -> string(s, "phone");
            case JSON -> s.setType("object");
            case CHOICE -> {
                s.setType("string");
                s.setEnum(new ArrayList<>(f.choices()));
            }
            case MODEL -> {
                io.swagger.v3.oas.models.media.Schema r = ref(schema, f.model());
                if (schema.model(f.model()).map(Model::isEntity).orElse(false)) {
                    r.addExtension("x-reference", "by-id");
                }
                return wrap(f, r);
            }
        }
        if (f.min() != null) {
            s.setMinimum(f.min());
        }
        if (f.max() != null) {
            s.setMaximum(f.max());
        }
        return wrap(f, s);
    }

    /** A field's business rules as extensions; a computed field is also readOnly. */
    private static void rules(Field f, io.swagger.v3.oas.models.media.Schema<?> p) {
        io.joshuasalcedo.schema.FieldRules r = f.rules();
        if (r.isComputed()) {
            p.setReadOnly(true);
            p.addExtension("x-computed", r.computed());
        }
        if (!r.requiredWhen().isEmpty()) {
            p.addExtension("x-required-when", r.requiredWhen());
        }
        if (!r.readOnlyWhen().isEmpty()) {
            p.addExtension("x-read-only-when", r.readOnlyWhen());
        }
        if (r.unique()) {
            p.addExtension("x-unique", true);
        }
        if (r.immutable()) {
            p.addExtension("x-immutable", true);
        }
        if (!r.defaultValue().isEmpty()) {
            p.addExtension("x-default", r.defaultValue());
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static io.swagger.v3.oas.models.media.Schema<?> wrap(Field f, io.swagger.v3.oas.models.media.Schema s) {
        io.swagger.v3.oas.models.media.Schema out = f.repeated() ? new ArraySchema().items(s) : s;
        if (!f.description().isEmpty()) {
            out.setDescription(f.description());
        }
        return out;
    }

    private static void string(io.swagger.v3.oas.models.media.Schema<?> s, String format) {
        s.setType("string");
        s.setFormat(format);
    }

    private static io.swagger.v3.oas.models.media.Schema<?> ref(Schema schema, String modelId) {
        String name = schema.declaredModel(modelId).map(Model::displayName).orElse(Names.pascal(modelId));
        return new io.swagger.v3.oas.models.media.Schema<>().$ref("#/components/schemas/" + name);
    }

    private static String collection(String modelId) {
        return "/" + Names.plural(modelId);
    }

    private static void crud(Model model, Paths paths) {
        String name = model.displayName();
        Content one = json(new io.swagger.v3.oas.models.media.Schema<>().$ref("#/components/schemas/" + name));
        Content many = json(new ArraySchema().items(
                new io.swagger.v3.oas.models.media.Schema<>().$ref("#/components/schemas/" + name)));
        paths.addPathItem(collection(model.id()), new PathItem()
                .get(new Operation().operationId("list" + Names.pascal(Names.plural(model.id())))
                             .responses(ok(many)))
                .post(new Operation().operationId("create" + name)
                              .requestBody(new RequestBody().required(true).content(one)).responses(ok(one))));
        Parameter id = new Parameter().name("id").in("path").required(true)
                .schema(new io.swagger.v3.oas.models.media.StringSchema());
        paths.addPathItem(collection(model.id()) + "/{id}", new PathItem()
                .get(new Operation().operationId("get" + name).addParametersItem(id).responses(ok(one)))
                .patch(new Operation().operationId("update" + name).addParametersItem(id)
                               .requestBody(new RequestBody().required(true).content(one)).responses(ok(one)))
                .delete(new Operation().operationId("delete" + name).addParametersItem(id)
                                .responses(new ApiResponses().addApiResponse("204", new ApiResponse().description("Deleted")))));
    }

    private void command(Action action, Schema schema, Paths paths) {
        String verb = io.joshuasalcedo.schema.Ids.fromDisplayName(action.name());
        boolean existing = action.target() == Action.Target.EXISTING;
        String path = collection(action.model()) + (existing ? "/{id}/" : "/") + verb;
        Operation op = new Operation().operationId(action.name());
        if (!action.description().isEmpty()) {
            op.summary(action.description());
        }
        if (existing) {
            op.addParametersItem(new Parameter().name("id").in("path").required(true)
                                         .schema(new io.swagger.v3.oas.models.media.StringSchema()));
        } else {
            op.addExtension("x-action", true);
        }
        if (!action.input().isEmpty()) {
            ObjectSchema input = new ObjectSchema();
            List<String> required = new ArrayList<>();
            for (Field f : action.input()) {
                input.addProperty(f.name(), property(f, schema));
                if (f.required()) {
                    required.add(f.name());
                }
            }
            if (!required.isEmpty()) {
                input.setRequired(required);
            }
            op.requestBody(new RequestBody().required(true).content(json(input)));
        }
        if (!action.rules().isEmpty()) {
            List<Map<String, String>> rules = new ArrayList<>();
            for (Rule r : action.rules()) {
                rules.add(Map.of("expression", r.expression(), "message", r.message()));
            }
            op.addExtension("x-rules", rules);
        }
        if (!action.steps().isEmpty()) {
            List<Map<String, String>> steps = new ArrayList<>();
            for (Step step : action.steps()) {
                Map<String, String> s = new LinkedHashMap<>();
                switch (step) {
                    case Step.Set set -> {
                        s.put("set", set.field());
                        s.put("to", set.expression());
                    }
                    case Step.Call call -> s.put("call", call.handler());
                    case Step.Emit emit -> s.put("emit", emit.event());
                }
                steps.add(s);
            }
            op.addExtension("x-steps", steps);
        }
        String modelName = schema.declaredModel(action.model()).map(Model::displayName).orElse(Names.pascal(action.model()));
        op.responses(ok(json(new io.swagger.v3.oas.models.media.Schema<>().$ref("#/components/schemas/" + modelName))));
        PathItem item = paths.get(path) == null ? new PathItem() : paths.get(path);
        paths.addPathItem(path, item.post(op));
    }

    private static Content json(io.swagger.v3.oas.models.media.Schema<?> schema) {
        return new Content().addMediaType("application/json", new MediaType().schema(schema));
    }

    private static ApiResponses ok(Content content) {
        return new ApiResponses().addApiResponse("200", new ApiResponse().description("OK").content(content));
    }
}

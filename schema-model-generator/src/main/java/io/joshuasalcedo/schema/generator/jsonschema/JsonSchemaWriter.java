package io.joshuasalcedo.schema.generator.jsonschema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.generator.SchemaWriter;
import io.swagger.v3.core.util.Json;

/**
 * Writes JSON Schema (draft 2020-12), one file ({@code schema.json}) with every model under {@code $defs}: for
 * forms, other languages and validators. Parents are {@code allOf}; a field pointing to an entity holds its ID (a
 * string), one holding a value object the object itself ({@code $ref}); required, choices, lengths, patterns, limits
 * and formats carry over. Actions have no place in JSON Schema and are left out.
 */
public final class JsonSchemaWriter implements SchemaWriter {

    @Override
    public String format() {
        return "jsonschema";
    }

    @Override
    public Map<String, String> write(Schema schema, List<Action> actions) {
        Map<String, Object> defs = new LinkedHashMap<>();
        for (Model model : schema.declaredModels()) {
            defs.put(model.displayName(), model(model, schema));
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        root.put("$defs", defs);
        try {
            return Map.of("schema.json", Json.pretty().writeValueAsString(root));
        } catch (Exception e) {
            throw new IllegalStateException("could not write JSON Schema: " + e.getMessage(), e);
        }
    }

    private Map<String, Object> model(Model model, Schema schema) {
        Map<String, Object> own = new LinkedHashMap<>();
        own.put("type", "object");
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (Field f : model.fields()) {
            properties.put(f.name(), field(f, schema));
            if (f.required() || f.identity()) {
                required.add(f.name());
            }
        }
        own.put("properties", properties);
        if (!required.isEmpty()) {
            own.put("required", required);
        }
        Map<String, Object> out = own;
        if (!model.parents().isEmpty()) {
            List<Object> all = new ArrayList<>();
            model.parents().forEach(p -> all.add(Map.of("$ref", ref(schema, p))));
            all.add(own);
            out = new LinkedHashMap<>();
            out.put("allOf", all);
        }
        out.put("title", model.displayName());
        if (!model.description().isEmpty()) {
            out.put("description", model.description());
        }
        return out;
    }

    private Map<String, Object> field(Field f, Schema schema) {
        Map<String, Object> s = new LinkedHashMap<>();
        switch (f.type()) {
            case TEXT -> {
                s.put("type", "string");
                if (!f.pattern().isEmpty()) {
                    s.put("pattern", "^(?:" + f.pattern() + ")$");
                }
                if (f.minLength() != null) {
                    s.put("minLength", f.minLength());
                }
                if (f.maxLength() != null) {
                    s.put("maxLength", f.maxLength());
                }
                schema.lifecycle(f.lifecycle()).ifPresent(l -> s.put("enum", l.states().stream().map(st -> st.code()).toList()));
            }
            case INTEGER -> s.put("type", "integer");
            case DECIMAL -> s.put("type", "number");
            case BOOLEAN -> s.put("type", "boolean");
            case DATE -> format(s, "date");
            case TIMESTAMP -> format(s, "date-time");
            case TIME -> format(s, "time");
            case DURATION -> format(s, "duration");
            case UUID -> format(s, "uuid");
            case URL -> format(s, "uri");
            case EMAIL -> format(s, "email");
            case PHONE -> {
                s.put("type", "string");
                s.put("pattern", "^\\+[1-9][0-9]{6,14}$");
            }
            case CHOICE -> s.put("enum", f.choices());
            case JSON -> {
            }
            case MODEL -> {
                Model target = schema.model(f.model()).orElse(null);
                if (target != null && target.isEntity()) {
                    s.put("type", "string");
                    s.put("$comment", "the ID of a " + target.displayName());
                } else {
                    s.put("$ref", ref(schema, f.model()));
                }
            }
        }
        if (!f.codec().isEmpty()) {
            s.put(FIELD_CODEC_EXTENSION, f.codec());
        }
        if (f.min() != null) {
            s.put("minimum", f.min());
        }
        if (f.max() != null) {
            s.put("maximum", f.max());
        }
        Map<String, Object> out = s;
        if (f.repeated()) {
            out = new LinkedHashMap<>();
            out.put("type", "array");
            out.put("items", s);
            if (f.required()) {
                out.put("minItems", 1);
            }
        }
        if (!f.description().isEmpty()) {
            out.put("description", f.description());
        }
        if (f.rules().isComputed()) {
            out.put("readOnly", true);
        }
        return out;
    }

    private static void format(Map<String, Object> s, String format) {
        s.put("type", "string");
        s.put("format", format);
    }

    private static String ref(Schema schema, String modelId) {
        return "#/$defs/" + schema.declaredModel(modelId).map(Model::displayName).orElse(modelId);
    }
}

package io.joshuasalcedo.schema.generator.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.Invariant;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.generator.Names;
import io.joshuasalcedo.schema.generator.SchemaWriter;

/**
 * Writes PostgreSQL {@code CREATE TABLE} statements ({@code schema.sql}), one table per entity with every field it
 * has (inherited ones too: tables do not inherit).
 * <ul>
 *     <li>Tables are named in the plural, columns in snake case; identity fields make the primary key, or an
 *     {@code id text} column does for an entity without them (records then get a UUID). A {@code version} column
 *     holds the record version that {@code RecordRepository.save} checks.</li>
 *     <li>A field pointing to another entity is a {@code <name>_id} column; the foreign keys are added at the end,
 *     so tables that point to each other load in any order. Value objects and JSON are {@code jsonb}.</li>
 *     <li>Required is {@code NOT NULL}; choices, lifecycle states, limits, lengths and patterns are {@code CHECK}s.
 *     Invariants are written as comments (CEL is not SQL).</li>
 * </ul>
 * {@link SqlReader} reads the result back to the same models.
 */
public final class SqlWriter implements SchemaWriter {

    @Override
    public String format() {
        return "sql";
    }

    @Override
    public Map<String, String> write(Schema schema, List<Action> actions) {
        StringBuilder out = new StringBuilder("-- Written by schema-model-generator\n\n");
        List<String> foreignKeys = new ArrayList<>();
        for (Model declared : schema.declaredModels()) {
            if (!declared.isEntity()) {
                continue;
            }
            Model model = schema.requireModel(declared.id());
            String table = table(model.id());
            List<String> lines = new ArrayList<>();
            List<String> keys = new ArrayList<>();
            if (model.identityFields().isEmpty()) {
                lines.add("    id text NOT NULL");
                keys.add("id");
            }
            for (Field f : model.fields()) {
                String column = column(f, schema);
                lines.add("    " + column + " " + type(f, schema) + (f.required() || f.identity() ? " NOT NULL" : "")
                          + (f.rules().unique() ? " UNIQUE" : "") + defaultClause(f) + checks(f, column, schema));
                if (f.identity()) {
                    keys.add(column);
                }
                String target = referencedEntity(f, schema);
                if (target != null && !f.repeated()) {
                    foreignKeys.add("ALTER TABLE " + table + " ADD FOREIGN KEY (" + column + ") REFERENCES "
                                    + table(target) + " (" + primaryKey(schema.requireModel(target)) + ");");
                }
            }
            lines.add("    version bigint NOT NULL DEFAULT 1");
            lines.add("    PRIMARY KEY (" + String.join(", ", keys) + ")");
            if (!model.equality().isEmpty()) { // the fields that make two records the same thing
                lines.add("    UNIQUE (" + String.join(", ", model.equality().stream()
                        .map(n -> column(model.field(n).orElseThrow(), schema)).toList()) + ")");
            }
            if (!model.description().isEmpty()) {
                out.append("-- ").append(model.description().replaceAll("\\s+", " ")).append('\n');
            }
            for (Field f : model.fields()) {
                if (f.rules().isComputed()) {
                    out.append("-- computed: ").append(column(f, schema)).append(" = ").append(f.rules().computed())
                            .append('\n');
                }
            }
            for (Invariant i : model.invariants()) {
                out.append("-- invariant: ").append(i.expression()).append(" (").append(i.message()).append(")\n");
            }
            out.append("CREATE TABLE ").append(table).append(" (\n").append(String.join(",\n", lines)).append("\n);\n\n");
        }
        foreignKeys.forEach(fk -> out.append(fk).append('\n'));
        return Map.of("schema.sql", out.toString());
    }

    private static String table(String modelId) {
        return Names.snake(Names.plural(modelId.replace('-', '_')));
    }

    private static String column(Field f, Schema schema) {
        return referencedEntity(f, schema) != null && !f.repeated()
                ? Names.snake(f.name()) + "_id" : Names.snake(f.name());
    }

    private static String primaryKey(Model model) {
        List<Field> ids = model.identityFields();
        return ids.size() == 1 ? Names.snake(ids.getFirst().name()) : "id";
    }

    /** The entity a field points to, or null when it holds a value. */
    private static String referencedEntity(Field f, Schema schema) {
        if (f.type() != io.joshuasalcedo.schema.FieldType.MODEL) {
            return null;
        }
        return schema.model(f.model()).filter(Model::isEntity).map(Model::id).orElse(null);
    }

    private static String type(Field f, Schema schema) {
        String base = switch (f.type()) {
            case TEXT -> f.maxLength() != null ? "varchar(" + f.maxLength() + ")" : "text";
            case INTEGER -> "bigint";
            case DECIMAL -> f.scale() != null ? "numeric(38, " + f.scale() + ")" : "numeric";
            case BOOLEAN -> "boolean";
            case DATE -> "date";
            case TIMESTAMP -> "timestamptz";
            case TIME -> "time";
            case DURATION -> "interval";
            case UUID -> "uuid";
            case URL, EMAIL, PHONE, CHOICE -> "text";
            case JSON -> "jsonb";
            case MODEL -> referencedEntity(f, schema) != null ? "text" : "jsonb";
        };
        if (!f.repeated()) {
            return base;
        }
        return base.equals("jsonb") ? "jsonb" : base + "[]";
    }

    private static String checks(Field f, String column, Schema schema) {
        List<String> checks = new ArrayList<>();
        List<String> allowed = new ArrayList<>(f.choices());
        schema.lifecycle(f.lifecycle()).ifPresent(l -> l.states().forEach(s -> allowed.add(s.code())));
        if (!allowed.isEmpty() && !f.repeated()) {
            checks.add(column + " IN (" + String.join(", ", allowed.stream().map(SqlWriter::literal).toList()) + ")");
        }
        if (!f.repeated()) {
            if (f.min() != null) {
                checks.add(column + " >= " + f.min().toPlainString());
            }
            if (f.max() != null) {
                checks.add(column + " <= " + f.max().toPlainString());
            }
            if (f.minLength() != null) {
                checks.add("char_length(" + column + ") >= " + f.minLength());
            }
            if (!f.pattern().isEmpty()) {
                checks.add(column + " ~ " + literal("^(?:" + f.pattern() + ")$"));
            }
        }
        return checks.isEmpty() ? "" : " CHECK (" + String.join(" AND ", checks) + ")";
    }

    /** A default SQL can hold: a number, text, true/false, today or now; other expressions stay with the model. */
    private static String defaultClause(Field f) {
        String d = f.rules().defaultValue().strip();
        if (d.isEmpty()) {
            return "";
        }
        if (d.equals("today")) {
            return " DEFAULT CURRENT_DATE";
        }
        if (d.equals("now")) {
            return " DEFAULT now()";
        }
        if (d.matches("-?\\d+(\\.\\d+)?|true|false")) {
            return " DEFAULT " + d;
        }
        if (d.matches("'(?:[^'\\\\]|\\\\.)*'")) {
            return " DEFAULT " + literal(d.substring(1, d.length() - 1));
        }
        return "";
    }

    private static String literal(String s) {
        return "'" + s.replace("'", "''") + "'";
    }
}

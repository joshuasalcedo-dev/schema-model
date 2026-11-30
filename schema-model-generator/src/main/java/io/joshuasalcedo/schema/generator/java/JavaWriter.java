package io.joshuasalcedo.schema.generator.java;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.FieldType;
import io.joshuasalcedo.schema.Invariant;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Normalize;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.generator.Names;
import io.joshuasalcedo.schema.generator.SchemaWriter;
import io.joshuasalcedo.schema.record.FieldCodecs;

/**
 * Writes the models as Java records that check their own values when they are made, with nothing but the JDK: no
 * validation library, no schema-model at runtime.
 * <pre>{@code
 * new Customer("c-1", "ana@example", "active", null);
 * // ValidationException: Customer: email must be an email address like ana@example.com
 * }</pre>
 * <ul>
 *     <li>A model is a record of every field it has, its own and inherited. A model that others extend is also an
 *     interface (its fields as accessors) that their records implement, so a field holding it takes any of them;
 *     its own record is then {@code <Name>Record}.</li>
 *     <li>A field pointing to another model holds that model's type ({@code Customer customer}), a repeated field a
 *     {@code List}. Types: String, Long, BigDecimal, Boolean, LocalDate, Instant, LocalTime, Duration, UUID, URI,
 *     Object for JSON.</li>
 *     <li>The constructor applies the clean-ups (trim, lower case, upper case, collapse spaces, digits only, blank to
 *     absent) and the decimal scale, then checks required fields, lengths, patterns, limits, choices, lifecycle states,
 *     emails and phone numbers. It collects every problem and throws one {@code ValidationException} listing them.</li>
 *     <li>Invariants are CEL, which plain Java does not run: they are listed in the record's documentation, for
 *     schema-model to check.</li>
 * </ul>
 */
public final class JavaWriter implements SchemaWriter {

    private static final String EMAIL = "[^@\\\\s]+@[^@\\\\s]+\\\\.[^@\\\\s.]+";
    private static final String PHONE = "\\\\+[1-9][0-9]{6,14}";

    private final String packageName;
    private final FieldCodecs codecs;
    private final boolean sealedModelInterfaces;

    /**
     * Writes into a package.
     *
     * @param packageName e.g. {@code com.example.model}
     */
    public JavaWriter(String packageName) {
        this(packageName, FieldCodecs.NONE, false);
    }

    /** Configures typed fields and optional closed Java model hierarchies. */
    public JavaWriter(String packageName, FieldCodecs codecs, boolean sealedModelInterfaces) {
        this.packageName = packageName;
        this.codecs = java.util.Objects.requireNonNull(codecs);
        this.sealedModelInterfaces = sealedModelInterfaces;
    }

    @Override
    public String format() {
        return "java";
    }

    @Override
    public Map<String, String> write(Schema schema, List<Action> actions) {
        Map<String, String> files = new LinkedHashMap<>();
        String dir = packageName.replace('.', '/') + "/";
        files.put(dir + "ValidationException.java", validationException());
        for (Model declared : schema.declaredModels()) {
            Model model = schema.requireModel(declared.id());
            String name = typeName(declared);
            if (hasChildren(schema, declared)) {
                files.put(dir + name + ".java", contract(declared, schema));
                files.put(dir + name + "Record.java", record(model, name + "Record", List.of(name), schema));
            } else {
                List<String> parents = declared.parents().stream()
                        .map(p -> schema.declaredModel(p).map(JavaWriter::typeName).orElse(Names.pascal(p))).toList();
                files.put(dir + name + ".java", record(model, name, parents, schema));
            }
        }
        return files;
    }

    private static String typeName(Model model) {
        return Names.javaIdentifier(Names.pascal(model.displayName()));
    }

    private static boolean hasChildren(Schema schema, Model model) {
        return schema.descendants(model.id()).size() > 1;
    }

    // ---------- interface for a model others extend ----------

    private String contract(Model model, Schema schema) {
        Imports imports = new Imports();
        StringBuilder body = new StringBuilder();
        for (Field f : model.fields()) {
            String type = javaType(f, schema, imports);
            body.append("\n    /** @return ").append(doc(f.description().isEmpty() ? f.name() : f.description()))
                    .append(" */\n    ").append(type).append(' ').append(Names.javaIdentifier(f.name())).append("();\n");
        }
        String parents = model.parents().stream()
                .map(p -> schema.declaredModel(p).map(JavaWriter::typeName).orElse(Names.pascal(p)))
                .reduce((a, b) -> a + ", " + b).map(s -> " extends " + s).orElse("");
        String name = typeName(model);
        String permits = "";
        if (sealedModelInterfaces) {
            var children = new ArrayList<String>();
            children.add(name + "Record");
            schema.declaredModels().stream().filter(child -> child.parents().contains(model.id()))
                    .map(JavaWriter::typeName).forEach(children::add);
            permits = " permits " + String.join(", ", children);
        }
        return header(imports) + "/**\n * " + doc(describe(model)) + "\n */\npublic "
               + (sealedModelInterfaces ? "sealed " : "") + "interface " + name
               + parents + permits + " {\n" + body + "}\n";
    }

    // ---------- record ----------

    private String record(Model model, String name, List<String> interfaces, Schema schema) {
        Imports imports = new Imports();
        imports.add("java.util.ArrayList");
        imports.add("java.util.List");
        List<String> components = new ArrayList<>();
        List<String> statics = new ArrayList<>();
        StringBuilder checks = new StringBuilder();
        StringBuilder params = new StringBuilder();
        for (Field f : model.fields()) {
            String id = Names.javaIdentifier(f.name());
            String type = javaType(f, schema, imports);
            components.add(type + " " + id);
            params.append(" * @param ").append(id).append(' ')
                    .append(doc(f.description().isEmpty() ? f.name() : f.description())).append('\n');
            checks.append(check(f, id, schema, imports, statics));
        }
        StringBuilder doc = new StringBuilder("/**\n * ").append(doc(describe(model))).append("\n");
        List<String> engineRules = new ArrayList<>();
        for (Field f : model.fields()) {
            io.joshuasalcedo.schema.FieldRules r = f.rules();
            if (r.isComputed()) {
                engineRules.add(f.name() + " is computed: " + r.computed());
            }
            if (!r.requiredWhen().isEmpty()) {
                engineRules.add(f.name() + " is required when " + r.requiredWhen());
            }
            if (!r.readOnlyWhen().isEmpty()) {
                engineRules.add(f.name() + " cannot change while " + r.readOnlyWhen());
            }
            if (r.unique()) {
                engineRules.add(f.name() + " is unique among records");
            }
            if (r.immutable()) {
                engineRules.add(f.name() + " cannot change once set");
            }
            if (!r.defaultValue().isEmpty()) {
                engineRules.add(f.name() + " defaults to " + r.defaultValue());
            }
        }
        if (!engineRules.isEmpty()) {
            doc.append(" * <p>\n * Rules across records and over time, kept by schema-model, not by this record:\n * <ul>\n");
            engineRules.forEach(r -> doc.append(" *     <li>").append(doc(r)).append("</li>\n"));
            doc.append(" * </ul>\n");
        }
        if (!model.invariants().isEmpty()) {
            doc.append(" * <p>\n * Invariants, checked by schema-model (CEL), not by this record:\n * <ul>\n");
            for (Invariant i : model.invariants()) {
                doc.append(" *     <li>{@code ").append(doc(i.expression())).append("}: ").append(doc(i.message()))
                        .append("</li>\n");
            }
            doc.append(" * </ul>\n");
        }
        doc.append(" *\n").append(params).append(" */\n");
        String implementsClause = interfaces.isEmpty() ? "" : " implements " + String.join(", ", interfaces);
        StringBuilder out = new StringBuilder(header(imports)).append(doc)
                .append("public record ").append(name).append("(\n        ")
                .append(String.join(",\n        ", components)).append(")").append(implementsClause).append(" {\n");
        statics.forEach(s -> out.append("\n    ").append(s));
        if (!statics.isEmpty()) {
            out.append('\n');
        }
        out.append("\n    /** Cleans up the values and checks them all; throws one ValidationException listing every problem. */\n")
                .append("    public ").append(name).append(" {\n")
                .append("        List<String> problems = new ArrayList<>();\n")
                .append(checks)
                .append("        if (!problems.isEmpty()) {\n")
                .append("            throw new ValidationException(\"").append(name).append("\", problems);\n")
                .append("        }\n    }\n");
        out.append(equality(model, name, imports));
        out.append("}\n");
        String text = out.toString();
        return imports.names.contains("java.util.Objects") && !text.contains("import java.util.Objects;")
                ? text.replaceFirst("import java.util.List;", "import java.util.List;\nimport java.util.Objects;")
                : text;
    }

    private String check(Field f, String id, Schema schema, Imports imports, List<String> statics) {
        StringBuilder c = new StringBuilder();
        String constant = Names.snake(f.name()).toUpperCase(java.util.Locale.ROOT);
        if (f.repeated()) {
            c.append("        ").append(id).append(" = ").append(id).append(" == null ? List.of() : List.copyOf(")
                    .append(id).append(");\n");
            if (f.required()) {
                c.append("        if (").append(id).append(".isEmpty()) {\n            problems.add(\"").append(f.name())
                        .append(" needs at least one value\");\n        }\n");
            }
            return c.toString();
        }
        // clean-ups first, as schema-model does
        if (f.type() == FieldType.TEXT || f.type() == FieldType.CHOICE) {
            for (Normalize n : f.normalize()) {
                String expr = switch (n) {
                    case TRIM -> id + ".strip()";
                    case LOWERCASE -> id + ".toLowerCase(java.util.Locale.ROOT)";
                    case UPPERCASE -> id + ".toUpperCase(java.util.Locale.ROOT)";
                    case COLLAPSE_SPACES -> id + ".strip().replaceAll(\"\\\\s+\", \" \")";
                    case DIGITS_ONLY -> id + ".replaceAll(\"[^0-9]\", \"\")";
                    case BLANK_TO_ABSENT -> id + ".isBlank() ? null : " + id;
                    default -> null;
                };
                if (expr != null) {
                    c.append("        if (").append(id).append(" != null) {\n            ").append(id).append(" = ")
                            .append(expr).append(";\n        }\n");
                }
            }
        }
        if (f.type() == FieldType.DECIMAL && f.scale() != null) {
            imports.add("java.math.RoundingMode");
            c.append("        if (").append(id).append(" != null) {\n            ").append(id).append(" = ").append(id)
                    .append(".setScale(").append(f.scale()).append(", RoundingMode.HALF_EVEN);\n        }\n");
        }
        List<String> rules = new ArrayList<>();
        switch (f.type()) {
            case TEXT -> {
                if (f.minLength() != null) {
                    rules.add("if (" + id + ".codePointCount(0, " + id + ".length()) < " + f.minLength()
                              + ") {\n                problems.add(\"" + f.name() + " must have at least " + f.minLength()
                              + " characters\");\n            }");
                }
                if (f.maxLength() != null) {
                    rules.add("if (" + id + ".codePointCount(0, " + id + ".length()) > " + f.maxLength()
                              + ") {\n                problems.add(\"" + f.name() + " must have at most " + f.maxLength()
                              + " characters\");\n            }");
                }
                if (!f.pattern().isEmpty()) {
                    imports.add("java.util.regex.Pattern");
                    statics.add("private static final Pattern " + constant + "_PATTERN = Pattern.compile("
                                + javaString(f.pattern()) + ");");
                    rules.add("if (!" + constant + "_PATTERN.matcher(" + id + ").matches()) {\n                problems.add(\""
                              + f.name() + " does not match \" + " + constant + "_PATTERN.pattern());\n            }");
                }
                schema.lifecycle(f.lifecycle()).ifPresent(l -> {
                    imports.add("java.util.Set");
                    statics.add("private static final Set<String> " + constant + "_STATES = Set.of("
                                + String.join(", ", l.states().stream().map(s -> javaString(s.code())).toList()) + ");");
                    rules.add("if (!" + constant + "_STATES.contains(" + id + ")) {\n                problems.add(\""
                              + f.name() + " must be one of \" + " + constant + "_STATES);\n            }");
                });
            }
            case CHOICE -> {
                imports.add("java.util.Set");
                statics.add("private static final Set<String> " + constant + "_CHOICES = Set.of("
                            + String.join(", ", f.choices().stream().map(JavaWriter::javaString).toList()) + ");");
                rules.add("if (!" + constant + "_CHOICES.contains(" + id + ")) {\n                problems.add(\""
                          + f.name() + " must be one of \" + " + constant + "_CHOICES);\n            }");
            }
            case EMAIL -> rules.add("if (!" + id + ".matches(\"" + EMAIL + "\")) {\n                problems.add(\""
                                    + f.name() + " must be an email address like ana@example.com\");\n            }");
            case PHONE -> rules.add("if (!" + id + ".matches(\"" + PHONE + "\")) {\n                problems.add(\""
                                    + f.name() + " must be an international phone number like +639171234567\");\n            }");
            case INTEGER, DECIMAL -> {
                String number = f.type() == FieldType.INTEGER ? "BigDecimal.valueOf(" + id + ")" : id;
                if (f.min() != null || f.max() != null) {
                    imports.add("java.math.BigDecimal");
                }
                if (f.min() != null) {
                    rules.add("if (" + number + ".compareTo(new BigDecimal(\"" + f.min().toPlainString()
                              + "\")) < 0) {\n                problems.add(\"" + f.name() + " must be at least "
                              + f.min().toPlainString() + "\");\n            }");
                }
                if (f.max() != null) {
                    rules.add("if (" + number + ".compareTo(new BigDecimal(\"" + f.max().toPlainString()
                              + "\")) > 0) {\n                problems.add(\"" + f.name() + " must be at most "
                              + f.max().toPlainString() + "\");\n            }");
                }
            }
            default -> {
            }
        }
        if (f.required() || f.identity()) {
            c.append("        if (").append(id).append(" == null) {\n            problems.add(\"").append(f.name())
                    .append(" is required\");\n        }");
            c.append(rules.isEmpty() ? "\n" : " else {\n            " + String.join("\n            ", rules) + "\n        }\n");
        } else if (!rules.isEmpty()) {
            c.append("        if (").append(id).append(" != null) {\n            ")
                    .append(String.join("\n            ", rules)).append("\n        }\n");
        }
        return c.toString();
    }

    /** equals and hashCode over the equality fields, when the model names them (a record compares all otherwise). */
    private static String equality(Model model, String name, Imports imports) {
        if (model.equality().isEmpty()) {
            return "";
        }
        imports.add("java.util.Objects");
        List<String> ids = model.equality().stream().map(Names::javaIdentifier).toList();
        StringBuilder eq = new StringBuilder();
        for (String id : ids) {
            eq.append(eq.isEmpty() ? "" : "\n                && ").append("Objects.equals(").append(id).append(", o.")
                    .append(id).append(')');
        }
        return "\n    /** Equal when " + String.join(", ", model.equality()) + " are. */\n"
               + "    @Override\n    public boolean equals(Object other) {\n"
               + "        return other instanceof " + name + " o\n                && " + eq + ";\n    }\n\n"
               + "    @Override\n    public int hashCode() {\n        return Objects.hash(" + String.join(", ", ids)
               + ");\n    }\n";
    }

    private String javaType(Field f, Schema schema, Imports imports) {
        String single = switch (f.type()) {
            case TEXT, CHOICE, EMAIL, PHONE -> "String";
            case INTEGER -> "Long";
            case DECIMAL -> imports.use("java.math.BigDecimal");
            case BOOLEAN -> "Boolean";
            case DATE -> imports.use("java.time.LocalDate");
            case TIMESTAMP -> imports.use("java.time.Instant");
            case TIME -> imports.use("java.time.LocalTime");
            case DURATION -> imports.use("java.time.Duration");
            case UUID -> imports.use("java.util.UUID");
            case URL -> imports.use("java.net.URI");
            case JSON -> f.codec().isEmpty() ? "Object" : codecs.require(f.codec()).valueType().getCanonicalName();
            case MODEL -> schema.declaredModel(f.model()).map(JavaWriter::typeName).orElse(Names.pascal(f.model()));
        };
        return f.repeated() ? "List<" + single + ">" : single;
    }

    // ---------- text ----------

    private String header(Imports imports) {
        StringBuilder out = new StringBuilder("// Written by schema-model-generator.\npackage ").append(packageName)
                .append(";\n\n");
        imports.names.forEach(i -> out.append("import ").append(i).append(";\n"));
        return out.append(imports.names.isEmpty() ? "" : "\n").toString();
    }

    private String validationException() {
        return "// Written by schema-model-generator.\npackage " + packageName + ";\n\n"
               + "import java.util.List;\n\n"
               + "/** Values that break their type's rules: every problem at once. */\n"
               + "public class ValidationException extends IllegalArgumentException {\n\n"
               + "    private final String type;\n    private final List<String> problems;\n\n"
               + "    /**\n     * @param type     the type that refused its values\n     * @param problems what is wrong, each in a sentence\n     */\n"
               + "    public ValidationException(String type, List<String> problems) {\n"
               + "        super(type + \": \" + String.join(\"; \", problems));\n"
               + "        this.type = type;\n        this.problems = List.copyOf(problems);\n    }\n\n"
               + "    /** @return the type that refused its values */\n    public String type() {\n        return type;\n    }\n\n"
               + "    /** @return what is wrong, each in a sentence */\n    public List<String> problems() {\n        return problems;\n    }\n}\n";
    }

    private static String describe(Model model) {
        return model.description().isEmpty() ? model.displayName() + "." : model.description();
    }

    private static String doc(String s) {
        return s.replace("*/", "*&#47;").replace("@", "&#64;").replace("<", "&lt;").replace(">", "&gt;")
                .replaceAll("\\s+", " ").strip();
    }

    private static String javaString(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** The imports of one file. */
    private static final class Imports {
        final TreeSet<String> names = new TreeSet<>();

        void add(String qualified) {
            names.add(qualified);
        }

        String use(String qualified) {
            names.add(qualified);
            return qualified.substring(qualified.lastIndexOf('.') + 1);
        }
    }
}

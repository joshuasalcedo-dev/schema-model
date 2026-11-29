package io.joshuasalcedo.schema.generator.sql;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.Ids;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.action.Expressions;
import io.joshuasalcedo.schema.generator.Imported;
import io.joshuasalcedo.schema.generator.Names;
import io.joshuasalcedo.schema.generator.SchemaReader;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.create.table.CheckConstraint;
import net.sf.jsqlparser.statement.create.table.ColDataType;
import net.sf.jsqlparser.statement.create.table.ColumnDefinition;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.create.table.ForeignKeyIndex;
import net.sf.jsqlparser.statement.create.table.Index;

/**
 * Reads {@code CREATE TABLE} statements (PostgreSQL, MySQL and most others) into entities.
 * <ul>
 *     <li>A table becomes an entity named after it in the singular ({@code order_lines} becomes {@code OrderLine});
 *     columns become fields in camel case ({@code created_at} becomes {@code createdAt}).</li>
 *     <li>Its primary key columns are the identity; {@code NOT NULL} makes a field required.</li>
 *     <li>A foreign key makes a MODEL field pointing to the referenced table's entity, named without its
 *     {@code _id} ({@code customer_id} becomes {@code customer}).</li>
 *     <li>Types: text types (with their length), integers, numerics (with their scale), floats, booleans, dates,
 *     timestamps, times, intervals as durations, uuid, json; arrays as repeated fields; PostgreSQL
 *     {@code CREATE TYPE ... AS ENUM}, MySQL {@code ENUM(...)} and {@code CHECK (col IN (...))} as CHOICEs.</li>
 *     <li>Other {@code CHECK}s that are simple comparisons become invariants ({@code CHECK (end_date >= start_date)}
 *     becomes {@code value.endDate >= value.startDate}); the rest are reported.</li>
 * </ul>
 * Statements that are not {@code CREATE TABLE} are passed over.
 */
public final class SqlReader implements SchemaReader {

    private static final Pattern ENUM_TYPE = Pattern.compile(
            "(?is)CREATE\\s+TYPE\\s+([\\w.\"]+)\\s+AS\\s+ENUM\\s*\\(([^)]*)\\)\\s*;?");
    private static final Pattern CHECK_IN = Pattern.compile(
            "(?is)\\(?\\s*\"?(\\w+)\"?\\s+IN\\s*\\(([^)]*)\\)\\s*\\)?");
    private static final Pattern ALTER_FK = Pattern.compile(
            "(?is)ALTER\\s+TABLE\\s+([\\w.\"]+)\\s+ADD\\s+(?:CONSTRAINT\\s+\\S+\\s+)?FOREIGN\\s+KEY\\s*\\(\\s*([\\w\"]+)\\s*\\)"
            + "\\s*REFERENCES\\s+([\\w.\"]+)[^;]*;?");
    private static final Pattern QUOTED = Pattern.compile("'((?:[^']|'')*)'");

    @Override
    public String format() {
        return "sql";
    }

    @Override
    public Imported read(String source) {
        List<String> warnings = new ArrayList<>();
        Map<String, List<String>> enums = new HashMap<>();
        Matcher m = ENUM_TYPE.matcher(source);
        while (m.find()) {
            enums.put(unquote(m.group(1)).toLowerCase(Locale.ROOT), quoted(m.group(2)));
        }
        String rest = ENUM_TYPE.matcher(source).replaceAll("");
        Map<String, Map<String, String>> alterKeys = new HashMap<>();
        Matcher alter = ALTER_FK.matcher(rest);
        while (alter.find()) {
            alterKeys.computeIfAbsent(unquote(alter.group(1)).toLowerCase(Locale.ROOT), k -> new HashMap<>())
                    .put(lower(alter.group(2)), unquote(alter.group(3)).toLowerCase(Locale.ROOT));
        }
        rest = ALTER_FK.matcher(rest).replaceAll("");

        List<CreateTable> tables = new ArrayList<>();
        for (String statement : rest.split(";")) {
            if (statement.isBlank()) {
                continue;
            }
            try {
                Statement parsed = CCJSqlParserUtil.parse(statement);
                if (parsed instanceof CreateTable ct) {
                    tables.add(ct);
                }
            } catch (Exception e) {
                String first = statement.strip().split("\\s+", 4).length > 2
                        ? String.join(" ", List.of(statement.strip().split("\\s+", 4)).subList(0, 3)) : statement.strip();
                warnings.add("could not read '" + first + " ...': " + e.getMessage().lines().findFirst().orElse(""));
            }
        }
        Map<String, String> modelOfTable = new LinkedHashMap<>();
        for (CreateTable t : tables) {
            String table = unquote(t.getTable().getName()).toLowerCase(Locale.ROOT);
            modelOfTable.put(table, Ids.fromDisplayName(Names.pascal(Names.singular(table))));
        }
        List<Model> models = new ArrayList<>();
        for (CreateTable t : tables) {
            models.add(model(t, enums, modelOfTable, alterKeys, warnings));
        }
        return new Imported(models, List.of(), warnings);
    }

    private Model model(CreateTable t, Map<String, List<String>> enums, Map<String, String> modelOfTable,
                        Map<String, Map<String, String>> alterKeys, List<String> warnings) {
        String table = unquote(t.getTable().getName()).toLowerCase(Locale.ROOT);
        Model.Builder model = Model.entity(Names.pascal(Names.singular(table))).id(modelOfTable.get(table));

        Set<String> primary = new LinkedHashSet<>();
        Set<String> uniqueColumns = new LinkedHashSet<>();
        List<String> equalityColumns = new ArrayList<>();
        Map<String, String> references = new HashMap<>(alterKeys.getOrDefault(table, Map.of()));
        Map<String, List<String>> choices = new HashMap<>();
        List<String> checks = new ArrayList<>();
        if (t.getIndexes() != null) {
            for (Index index : t.getIndexes()) {
                if (index instanceof ForeignKeyIndex fk) {
                    String target = unquote(fk.getTable().getName()).toLowerCase(Locale.ROOT);
                    fk.getColumnsNames().forEach(c -> references.put(lower(c), target));
                } else if (index instanceof CheckConstraint check) {
                    checks.add(check.getExpression().toString());
                } else if (index.getType() != null && index.getType().toUpperCase(Locale.ROOT).contains("PRIMARY")) {
                    index.getColumnsNames().forEach(c -> primary.add(lower(c)));
                } else if (index.getType() != null && index.getType().toUpperCase(Locale.ROOT).contains("UNIQUE")) {
                    List<String> cols = index.getColumnsNames().stream().map(SqlReader::lower).toList();
                    if (cols.size() == 1) {
                        uniqueColumns.add(cols.getFirst());
                    } else {
                        equalityColumns.addAll(cols);
                    }
                }
            }
        }
        for (ColumnDefinition col : t.getColumnDefinitions()) {
            String spec = col.getColumnSpecs() == null ? "" : String.join(" ", col.getColumnSpecs());
            String upper = spec.toUpperCase(Locale.ROOT);
            String name = lower(col.getColumnName());
            if (upper.contains("PRIMARY KEY")) {
                primary.add(name);
            }
            Matcher ref = Pattern.compile("(?i)REFERENCES\\s+([\\w.\"]+)").matcher(spec);
            if (ref.find()) {
                references.put(name, unquote(ref.group(1)).toLowerCase(Locale.ROOT));
            }
            Matcher check = Pattern.compile("(?is)CHECK\\s*(\\(.*\\))").matcher(spec);
            if (check.find()) {
                checks.add(check.group(1));
            }
        }
        List<String> invariants = new ArrayList<>();
        for (String check : checks) {
            Matcher in = CHECK_IN.matcher(check.strip());
            if (in.matches()) {
                choices.put(lower(in.group(1)), quoted(in.group(2)));
            } else {
                invariants.add(check);
            }
        }

        Map<String, String> fieldOfColumn = new HashMap<>();
        for (ColumnDefinition col : t.getColumnDefinitions()) {
            String column = lower(col.getColumnName());
            String spec = col.getColumnSpecs() == null ? "" : String.join(" ", col.getColumnSpecs()).toUpperCase(Locale.ROOT);
            String at = table + "." + column;
            Field.Builder field;
            String target = references.get(column);
            String fieldName;
            if (target != null && modelOfTable.containsKey(target)) {
                fieldName = Names.camel(column.replaceAll("_id$", ""));
                field = Field.model(fieldName, modelOfTable.get(target));
            } else {
                if (target != null) {
                    warnings.add(at + ": references " + target + ", which is not in the script; read as its value");
                }
                fieldName = Names.camel(column);
                field = typed(fieldName, col.getColDataType(), enums, choices.get(column), at, warnings);
            }
            fieldOfColumn.put(column, fieldName);
            if (primary.contains(column)) {
                field.identity().required();
            } else if (spec.contains("NOT NULL")) {
                field.required();
            }
            if (uniqueColumns.contains(column) || spec.matches("(^|.*\\s)UNIQUE(\\s.*|$)")) {
                field.unique();
            }
            String rawSpec = col.getColumnSpecs() == null ? "" : String.join(" ", col.getColumnSpecs());
            Matcher dflt = Pattern.compile("(?i)DEFAULT\\s+('(?:[^']|'')*'|-?\\d+(?:\\.\\d+)?|true|false|CURRENT_DATE|"
                                           + "CURRENT_TIMESTAMP|now\\s*\\(\\s*\\))").matcher(rawSpec);
            if (dflt.find()) {
                String d = dflt.group(1);
                String upperD = d.toUpperCase(Locale.ROOT);
                field.defaultValue(upperD.equals("CURRENT_DATE") ? "today"
                                   : upperD.startsWith("CURRENT_TIMESTAMP") || upperD.startsWith("NOW") ? "now"
                                   : d.toLowerCase(Locale.ROOT).matches("true|false") ? d.toLowerCase(Locale.ROOT) : d);
            }
            model.field(field);
        }
        if (!equalityColumns.isEmpty()) {
            model.equalBy(equalityColumns.stream().map(c -> fieldOfColumn.getOrDefault(c, Names.camel(c)))
                                  .toArray(String[]::new));
        }
        for (String check : invariants) {
            String cel = toCel(check, fieldOfColumn);
            if (cel != null) {
                // as in SQL, a CHECK holds when a value it compares is absent
                java.util.TreeSet<String> used = new java.util.TreeSet<>();
                Matcher ref = Pattern.compile("value\\.(\\w+)").matcher(cel);
                while (ref.find()) {
                    used.add(ref.group(1));
                }
                StringBuilder guarded = new StringBuilder();
                used.forEach(f -> guarded.append("!has(value.").append(f).append(") || "));
                cel = used.isEmpty() ? cel : guarded + "(" + cel + ")";
            }
            if (cel != null && Expressions.shared().check(cel, true).isEmpty()) {
                model.invariant(cel, "CHECK " + check.strip() + " does not hold");
            } else {
                warnings.add(table + ": CHECK " + check.strip() + " is not a simple comparison; left out");
            }
        }
        return model.build();
    }

    private static Field.Builder typed(String name, ColDataType type, Map<String, List<String>> enums,
                                       List<String> choices, String at, List<String> warnings) {
        String raw = type.getDataType().toLowerCase(Locale.ROOT).replace("\"", "");
        boolean array = raw.endsWith("[]") || type.getArrayData() != null && !type.getArrayData().isEmpty();
        String base = raw.replace("[]", "").strip();
        List<String> args = type.getArgumentsStringList() == null ? new ArrayList<>() : new ArrayList<>(type.getArgumentsStringList());
        Matcher inline = Pattern.compile("^([^(]*)\\((.*)\\)\\s*$").matcher(base); // varchar (120), numeric (12, 2)
        if (inline.matches()) {
            base = inline.group(1).strip();
            if (args.isEmpty()) {
                for (String a : inline.group(2).split(",")) {
                    args.add(a.strip());
                }
            }
        }
        Field.Builder f;
        if (choices != null && !choices.isEmpty()) {
            f = Field.choice(name, choices.toArray(String[]::new));
        } else if (enums.containsKey(base)) {
            f = Field.choice(name, enums.get(base).toArray(String[]::new));
        } else if (base.equals("enum")) {
            f = Field.choice(name, args.stream().map(SqlReader::unquoteLiteral).toArray(String[]::new));
        } else if (base.matches("(var)?char.*|character( varying)?|nvarchar|nchar|text|citext|clob|tinytext|mediumtext|longtext|string")) {
            f = Field.text(name);
            if (!args.isEmpty() && args.getFirst().matches("\\d+") && !base.contains("text")) {
                f.maxLength(Integer.parseInt(args.getFirst()));
            }
        } else if (base.matches("(small|big|tiny|medium)?int\\d?|integer|(small|big)?serial\\d?|long")) {
            f = Field.integer(name);
        } else if (base.matches("numeric|decimal|number")) {
            f = Field.decimal(name);
            if (args.size() > 1 && args.get(1).matches("\\d+")) {
                f.scale(Integer.parseInt(args.get(1)));
            }
        } else if (base.matches("real|float\\d?|double( precision)?|money")) {
            f = Field.decimal(name);
        } else if (base.matches("bool(ean)?|bit")) {
            f = Field.bool(name);
        } else if (base.equals("date")) {
            f = Field.date(name);
        } else if (base.matches("timestamp.*|datetime.*")) {
            f = Field.timestamp(name);
        } else if (base.matches("time( with(out)? time zone)?|timetz")) {
            f = Field.time(name);
        } else if (base.startsWith("interval")) {
            f = Field.duration(name);
        } else if (base.equals("uuid")) {
            f = Field.uuid(name);
        } else if (base.matches("jsonb?")) {
            f = Field.json(name);
        } else {
            warnings.add(at + ": type '" + raw + "' is read as text");
            f = Field.text(name);
        }
        return array ? f.repeated() : f;
    }

    /** A SQL comparison as CEL over {@code value}, or null when it is more than comparisons and logic. */
    static String toCel(String check, Map<String, String> fieldOfColumn) {
        String s = check.strip();
        while (s.startsWith("(") && s.endsWith(")") && balanced(s.substring(1, s.length() - 1))) {
            s = s.substring(1, s.length() - 1).strip();
        }
        StringBuilder out = new StringBuilder();
        Matcher token = Pattern.compile("'(?:[^']|'')*'|\\d+(?:\\.\\d+)?|\"?[A-Za-z_][\\w]*\"?|<>|!=|<=|>=|=|<|>|\\(|\\)|\\s+|.")
                .matcher(s);
        while (token.find()) {
            String t = token.group();
            String word = t.replace("\"", "").toLowerCase(Locale.ROOT);
            if (t.isBlank()) {
                out.append(' ');
            } else if (t.startsWith("'")) {
                out.append('\'').append(t, 1, t.length() - 1).append('\'');
            } else if (t.equals("=")) {
                out.append("==");
            } else if (t.equals("<>")) {
                out.append("!=");
            } else if (word.equals("and")) {
                out.append("&&");
            } else if (word.equals("or")) {
                out.append("||");
            } else if (word.equals("not")) {
                out.append('!');
            } else if (word.equals("true") || word.equals("false")) {
                out.append(word);
            } else if (word.matches("length|char_length|character_length")) {
                out.append("size");
            } else if (fieldOfColumn.containsKey(word)) {
                out.append("value.").append(fieldOfColumn.get(word));
            } else if (t.matches("\\d+(\\.\\d+)?|[()<>!]=?|[<>]")) {
                out.append(t);
            } else {
                return null;
            }
        }
        return out.toString().replaceAll("\\s+", " ").strip();
    }

    private static boolean balanced(String s) {
        int depth = 0;
        for (char c : s.toCharArray()) {
            depth += c == '(' ? 1 : c == ')' ? -1 : 0;
            if (depth < 0) {
                return false;
            }
        }
        return depth == 0;
    }

    private static List<String> quoted(String list) {
        List<String> out = new ArrayList<>();
        Matcher m = QUOTED.matcher(list);
        while (m.find()) {
            out.add(m.group(1).replace("''", "'"));
        }
        return out;
    }

    private static String unquoteLiteral(String s) {
        String t = s.strip();
        return t.startsWith("'") && t.endsWith("'") ? t.substring(1, t.length() - 1).replace("''", "'") : t;
    }

    private static String unquote(String name) {
        String n = name.replace("\"", "").replace("`", "");
        return n.contains(".") ? n.substring(n.lastIndexOf('.') + 1) : n;
    }

    private static String lower(String name) {
        return unquote(name).toLowerCase(Locale.ROOT);
    }
}

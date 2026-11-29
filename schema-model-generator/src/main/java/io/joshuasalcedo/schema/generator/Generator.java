package io.joshuasalcedo.schema.generator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import io.joshuasalcedo.schema.SchemaProblem;
import io.joshuasalcedo.schema.generator.java.JavaWriter;
import io.joshuasalcedo.schema.generator.jsonschema.JsonSchemaWriter;
import io.joshuasalcedo.schema.generator.openapi.OpenApiReader;
import io.joshuasalcedo.schema.generator.openapi.OpenApiWriter;
import io.joshuasalcedo.schema.generator.schemaorg.SchemaOrgHints;
import io.joshuasalcedo.schema.generator.sql.SqlReader;
import io.joshuasalcedo.schema.generator.sql.SqlWriter;

/**
 * Reads one format and writes another, from code or the command line.
 * <pre>{@code
 * Imported read = Generator.reader("sql").read(Files.readString(Path.of("schema.sql")));
 * Generator.writeFiles(Path.of("src/main/java"),
 *                      Generator.writer("java", "com.example.model").write(read.schema(), read.actions()));
 * }</pre>
 * Command line: {@code java -jar schema-model-generator.jar --from sql schema.sql --to java --package com.example
 * --out src/main/java [--schema-org]}. It prints what was left out and every problem with the models.
 */
public final class Generator {

    private Generator() {
    }

    /** @return the formats it reads */
    public static List<String> readFormats() {
        return List.of("openapi", "sql");
    }

    /** @return the formats it writes */
    public static List<String> writeFormats() {
        return List.of("openapi", "sql", "java", "jsonschema");
    }

    /**
     * A reader.
     *
     * @param format {@code openapi} or {@code sql}
     * @return the reader
     * @throws IllegalArgumentException for another format
     */
    public static SchemaReader reader(String format) {
        return switch (format) {
            case "openapi" -> new OpenApiReader();
            case "sql" -> new SqlReader();
            default -> throw new IllegalArgumentException("reads " + readFormats() + ", not '" + format + "'");
        };
    }

    /**
     * A writer.
     *
     * @param format      {@code openapi}, {@code sql}, {@code java} or {@code jsonschema}
     * @param javaPackage the package for {@code java}; ignored otherwise
     * @return the writer
     * @throws IllegalArgumentException for another format
     */
    public static SchemaWriter writer(String format, String javaPackage) {
        return switch (format) {
            case "openapi" -> new OpenApiWriter();
            case "sql" -> new SqlWriter();
            case "java" -> new JavaWriter(javaPackage == null ? "model" : javaPackage);
            case "jsonschema" -> new JsonSchemaWriter();
            default -> throw new IllegalArgumentException("writes " + writeFormats() + ", not '" + format + "'");
        };
    }

    /**
     * Writes files under a folder, making folders as needed.
     *
     * @param dir   the folder
     * @param files path relative to it -> content
     * @throws IOException when a file cannot be written
     */
    public static void writeFiles(Path dir, Map<String, String> files) throws IOException {
        for (Map.Entry<String, String> f : files.entrySet()) {
            Path path = dir.resolve(f.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, f.getValue(), StandardCharsets.UTF_8);
        }
    }

    /**
     * The command line.
     *
     * @param args {@code --from <format> <file> --to <format> --out <dir> [--package <name>] [--schema-org]}
     * @throws IOException when a file cannot be read or written
     */
    public static void main(String[] args) throws IOException {
        String from = null;
        String file = null;
        String to = null;
        String out = ".";
        String pkg = "model";
        boolean schemaOrg = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--from" -> {
                    from = args[++i];
                    file = args[++i];
                }
                case "--to" -> to = args[++i];
                case "--out" -> out = args[++i];
                case "--package" -> pkg = args[++i];
                case "--schema-org" -> schemaOrg = true;
                default -> {
                    System.err.println("unknown argument " + args[i]);
                    usage();
                    return;
                }
            }
        }
        if (from == null || to == null) {
            usage();
            return;
        }
        Imported read = reader(from).read(Files.readString(Path.of(file), StandardCharsets.UTF_8));
        if (schemaOrg) {
            read = SchemaOrgHints.apply(read);
        }
        read.warnings().forEach(w -> System.err.println("warning: " + w));
        List<SchemaProblem> problems = read.schema().validate();
        problems.forEach(p -> System.err.println("problem: " + p.message()));
        Map<String, String> files = writer(to, pkg).write(read.schema(), read.actions());
        writeFiles(Path.of(out), files);
        System.out.println(read.models().size() + " models, " + read.actions().size() + " actions -> " + files.size()
                           + " file(s) in " + out + (problems.isEmpty() ? "" : " (" + problems.size() + " problems)"));
    }

    private static void usage() {
        System.err.println("usage: --from " + readFormats() + " <file> --to " + writeFormats()
                           + " --out <dir> [--package <java package>] [--schema-org]");
    }
}

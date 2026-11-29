package io.joshuasalcedo.schema.generator;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Normalize;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.generator.java.JavaWriter;
import io.joshuasalcedo.schema.generator.jsonschema.JsonSchemaWriter;

/** The Java written compiles with the JDK alone and checks its values when made. */
class JavaWriterTest {

    static final Schema SCHEMA = Schema.builder()
            .model(Model.entity("Party").field(Field.text("id").identity().required())
                           .field(Field.text("name").required().maxLength(5).normalize(Normalize.TRIM)))
            .model(Model.entity("Customer").parent("party")
                           .field(Field.email("email").required())
                           .field(Field.choice("tier", "basic", "gold"))
                           .field(Field.decimal("balance").scale(2).min("0"))
                           .field(Field.text("tags").repeated())
                           .invariant("value.balance < 1000.0", "too rich"))
            .model(Model.entity("Order").field(Field.text("number").identity().required())
                           .field(Field.model("customer", "customer").required()))
            .build();

    @Test
    void recordsCheckEveryRuleAndListEveryProblem(@TempDir Path dir) throws Exception {
        Map<String, String> files = new JavaWriter("com.example.model").write(SCHEMA, List.of());
        assertThat(files).containsKeys("com/example/model/Party.java", "com/example/model/PartyRecord.java",
                                       "com/example/model/Customer.java", "com/example/model/Order.java",
                                       "com/example/model/ValidationException.java");
        assertThat(files.get("com/example/model/Customer.java"))
                .contains("public record Customer(", "implements Party", "too rich")
                .doesNotContain("jakarta");
        assertThat(files.get("com/example/model/Order.java")).contains("Customer customer");

        Generator.writeFiles(dir, files);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        List<String> sources = files.keySet().stream().map(f -> dir.resolve(f).toString()).toList();
        String[] args = java.util.stream.Stream.concat(java.util.stream.Stream.of("-d", dir.toString()), sources.stream())
                .toArray(String[]::new);
        assertThat(javac.run(null, null, null, args)).isZero();

        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{dir.toUri().toURL()})) {
            Class<?> customer = loader.loadClass("com.example.model.Customer");
            Constructor<?> make = customer.getDeclaredConstructors()[0];
            Object ok = make.newInstance("c-1", "  Ana ", "ana@example.com", "gold", new BigDecimal("1.5"), null);
            assertThat(customer.getMethod("name").invoke(ok)).isEqualTo("Ana");                // trimmed
            assertThat(customer.getMethod("balance").invoke(ok)).isEqualTo(new BigDecimal("1.50")); // scale 2
            assertThat(customer.getMethod("tags").invoke(ok)).isEqualTo(List.of());
            assertThat(loader.loadClass("com.example.model.Party").isInstance(ok)).isTrue();

            try {
                make.newInstance(null, "Anastasia", "nope", "platinum", new BigDecimal("-1"), null);
            } catch (InvocationTargetException e) {
                assertThat(e.getCause().getClass().getSimpleName()).isEqualTo("ValidationException");
                @SuppressWarnings("unchecked")
                List<String> problems = (List<String>) e.getCause().getClass().getMethod("problems").invoke(e.getCause());
                assertThat(problems).hasSize(5);
                assertThat(problems).contains("id is required", "name must have at most 5 characters",
                                              "email must be an email address like ana@example.com",
                                              "balance must be at least 0");
                assertThat(problems.get(3)).startsWith("tier must be one of");
                return;
            }
            throw new AssertionError("expected a ValidationException");
        }
    }

    @Test
    void jsonSchemaHasEveryModel() {
        String json = new JsonSchemaWriter().write(SCHEMA, List.of()).get("schema.json");
        assertThat(json).contains("\"$defs\"", "\"Customer\"", "\"allOf\"", "\"format\" : \"email\"",
                                  "\"enum\" : [ \"basic\", \"gold\" ]", "the ID of a Customer");
        assertThat(Files.exists(Path.of("."))).isTrue();
    }
}

package io.joshuasalcedo.schema.generator;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Constructor;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.Invariant;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.generator.java.JavaWriter;
import io.joshuasalcedo.schema.generator.openapi.OpenApiReader;
import io.joshuasalcedo.schema.generator.openapi.OpenApiWriter;
import io.joshuasalcedo.schema.generator.sql.SqlReader;
import io.joshuasalcedo.schema.generator.sql.SqlWriter;

/** Business rules survive the trip out to a format and back. */
class RulesRoundTripTest {

    static final Schema SCHEMA = Schema.builder()
            .model(Model.entity("Customer")
                           .field(Field.text("id").identity().required())
                           .field(Field.email("email").required().unique())
                           .field(Field.text("firstName").required())
                           .field(Field.text("lastName").required())
                           .field(Field.text("taxNumber").immutable())
                           .field(Field.choice("status", "active", "closed").defaultValue("'active'"))
                           .field(Field.date("since").defaultValue("today"))
                           .field(Field.text("closedReason").requiredWhen("value.status == 'closed'")
                                          .readOnlyWhen("value.status == 'closed'"))
                           .field(Field.integer("points"))
                           .field(Field.integer("doublePoints").computed("value.points * 2"))
                           .invariant(Invariant.of("value.points < 1000", "too many points").asWarning()
                                              .when("value.status == 'active'"))
                           .equalBy("firstName", "lastName"))
            .build();

    @Test
    void openApiKeepsEveryRule() {
        String yaml = new OpenApiWriter().write(SCHEMA, List.of()).get("openapi.yaml");
        Model back = new OpenApiReader().read(yaml).models().getFirst();
        Model original = SCHEMA.requireModel("customer");
        for (Field f : original.fields()) {
            assertThat(back.field(f.name()).orElseThrow().rules()).as(f.name()).isEqualTo(f.rules());
        }
        assertThat(back.equality()).containsExactly("firstName", "lastName");
        assertThat(back.invariants()).isEqualTo(original.invariants());
        assertThat(yaml).contains("readOnly: true");
    }

    @Test
    void sqlKeepsWhatSqlCanSay() {
        String sql = new SqlWriter().write(SCHEMA, List.of()).get("schema.sql");
        assertThat(sql).contains("email text NOT NULL UNIQUE", "UNIQUE (first_name, last_name)",
                                 "status text DEFAULT 'active'", "since date DEFAULT CURRENT_DATE",
                                 "-- computed: double_points = value.points * 2");
        Model back = new SqlReader().read(sql).models().getFirst();
        assertThat(back.field("email").orElseThrow().rules().unique()).isTrue();
        assertThat(back.equality()).containsExactly("firstName", "lastName");
        assertThat(back.field("status").orElseThrow().rules().defaultValue()).isEqualTo("'active'");
        assertThat(back.field("since").orElseThrow().rules().defaultValue()).isEqualTo("today");
    }

    @Test
    void javaRecordsAreEqualByTheEqualityFields(@TempDir Path dir) throws Exception {
        Map<String, String> files = new JavaWriter("rules").write(SCHEMA, List.of());
        assertThat(files.get("rules/Customer.java")).contains("Equal when firstName, lastName are",
                                                              "doublePoints is computed", "email is unique");
        Generator.writeFiles(dir, files);
        List<String> args = new java.util.ArrayList<>(List.of("-d", dir.toString()));
        files.keySet().forEach(f -> args.add(dir.resolve(f).toString()));
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new))).isZero();
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{dir.toUri().toURL()})) {
            Constructor<?> make = loader.loadClass("rules.Customer").getDeclaredConstructors()[0];
            Object a = make.newInstance("c-1", "a@example.com", "Ana", "Cruz", null, null, null, null, 1L, null);
            Object b = make.newInstance("c-2", "b@example.com", "Ana", "Cruz", "T", "active", null, null, 5L, null);
            Object c = make.newInstance("c-3", "c@example.com", "Ana", "Reyes", null, null, null, null, 1L, null);
            assertThat(a).isEqualTo(b).hasSameHashCodeAs(b).isNotEqualTo(c);
        }
    }
}

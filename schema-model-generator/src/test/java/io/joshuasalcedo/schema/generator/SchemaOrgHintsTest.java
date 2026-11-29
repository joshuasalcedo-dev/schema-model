package io.joshuasalcedo.schema.generator;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.generator.schemaorg.SchemaOrgHints;
import io.joshuasalcedo.schema.generator.sql.SqlReader;

class SchemaOrgHintsTest {

    @Test
    void schemaOrgFillsInWhatNamesLeaveUnsaid() {
        Imported read = SchemaOrgHints.apply(new SqlReader().read("""
                CREATE TABLE people (id text PRIMARY KEY, name text NOT NULL, url text, birth_date date);
                CREATE TABLE gadgets (id text PRIMARY KEY);
                """));
        Model person = read.models().getFirst();
        assertThat(person.description()).contains("person");
        assertThat(person.relatedArticles()).contains("https://schema.org/Person");
        assertThat(person.field("birthDate").orElseThrow().description()).isNotBlank();
        assertThat(read.warnings()).anyMatch(w -> w.contains("person.url") && w.contains("URL"));
        assertThat(read.models().get(1).relatedArticles()).isEmpty(); // no schema.org type named Gadget
    }
}

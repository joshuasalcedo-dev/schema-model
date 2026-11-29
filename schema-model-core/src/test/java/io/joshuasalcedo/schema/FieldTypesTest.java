package io.joshuasalcedo.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.engine.Engine;
import io.joshuasalcedo.schema.record.Record;
import io.joshuasalcedo.schema.record.RecordQuery;
import io.joshuasalcedo.schema.record.RecordQuery.Op;
import io.joshuasalcedo.schema.text.ValueFormats;

/** TIME, DURATION, JSON, UUID, URL, PHONE and EMAIL fields. */
class FieldTypesTest {

    private Engine engine;

    @BeforeEach
    void setUp() {
        engine = Engine.builder().build();
        engine.models().createModel(Model.entity("Site")
                .field(Field.text("code").identity().required())
                .field(Field.time("opensAt"))
                .field(Field.duration("responseTime"))
                .field(Field.json("settings"))
                .field(Field.uuid("externalId"))
                .field(Field.url("website"))
                .field(Field.phone("phone"))
                .field(Field.email("email"))
                .build());
    }

    private Record site() {
        return engine.create("site", Map.of(
                "code", "s-1", "opensAt", "08:30", "responseTime", "4h 30m",
                "settings", Map.of("floors", 3, "lifts", List.of("A", "B"), "ratio", 0.5),
                "externalId", "0F8FAD5B-D9CB-469F-A165-70867728950E", "website", "HTTPS://Example.COM/about",
                "phone", "+63 (917) 123-4567", "email", "Ana@Example.COM"));
    }

    @Test
    void valuesAreReadAndCleanedUp() {
        Map<String, Object> v = site().values();
        assertThat(v.get("opensAt")).isEqualTo(LocalTime.of(8, 30));
        assertThat(v.get("responseTime")).isEqualTo(Duration.ofMinutes(270));
        assertThat(v.get("settings")).isEqualTo(Map.of("floors", 3L, "lifts", List.of("A", "B"),
                                                       "ratio", new BigDecimal("0.5")));
        assertThat(v.get("externalId")).isEqualTo("0f8fad5b-d9cb-469f-a165-70867728950e");
        assertThat(v.get("website")).isEqualTo("https://example.com/about");
        assertThat(v.get("phone")).isEqualTo("+639171234567");
        assertThat(v.get("email")).isEqualTo("Ana@example.com");
    }

    @Test
    void isoDurationsWork() {
        Record r = engine.create("site", Map.of("code", "s-2", "responseTime", "PT8H"));
        assertThat(r.values().get("responseTime")).isEqualTo(Duration.ofHours(8));
    }

    @Test
    void badValuesAreRefusedWithEveryProblem() {
        assertThatThrownBy(() -> engine.create("site", Map.of(
                "code", "s-3", "opensAt", "25:00", "responseTime", "soon", "externalId", "123",
                "website", "ftp://example.com", "phone", "0917", "email", "nobody", "settings", new Object())))
                .isInstanceOf(SchemaException.class)
                .satisfies(e -> assertThat(((SchemaException) e).problems()).hasSize(7));
    }

    @Test
    void expressionsSeeTimesAsTextAndDurationsAsSeconds() {
        site();
        engine.defineAction(Action.named("CheckHours").on("site")
                                    .require("record.opensAt < '09:00:00'", "opens too late")
                                    .require("record.responseTime <= 18000", "too slow")
                                    .require("record.settings.floors == 3", "floors")
                                    .build());
        assertThat(engine.run("CheckHours", "s-1", Map.of()).version()).isEqualTo(2);
    }

    @Test
    void queriesCompareInTheFieldsType() {
        site();
        engine.create("site", Map.of("code", "s-2", "opensAt", "10:00", "responseTime", "P1D"));
        assertThat(engine.query(RecordQuery.of("site").where("opensAt", Op.LT, "09:00").build()).records())
                .extracting(Record::id).containsExactly("s-1");
        assertThat(engine.query(RecordQuery.of("site").where("responseTime", Op.GT, "PT5H").build()).records())
                .extracting(Record::id).containsExactly("s-2");
        assertThat(engine.query(RecordQuery.of("site").where("email", Op.CONTAINS, "example").build()).records())
                .extracting(Record::id).containsExactly("s-1");
        assertThatThrownBy(() -> engine.query(RecordQuery.of("site").where("settings", "x").build()))
                .isInstanceOf(SchemaException.class).hasMessageContaining("does not apply to JSON");
    }

    @Test
    void valuesReadWellForPeople() {
        Record r = site();
        ValueFormats formats = ValueFormats.defaults(engine.models().schema(), io.joshuasalcedo.schema.text.RecordLookup.of(engine));
        Field responseTime = engine.models().getModel("site").orElseThrow().field("responseTime").orElseThrow();
        assertThat(formats.text(responseTime, r.values().get("responseTime"))).isEqualTo("4h 30m");
    }
}

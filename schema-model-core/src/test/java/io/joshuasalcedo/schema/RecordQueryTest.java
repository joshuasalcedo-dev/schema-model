package io.joshuasalcedo.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.joshuasalcedo.schema.engine.Engine;
import io.joshuasalcedo.schema.record.Record;
import io.joshuasalcedo.schema.record.RecordPage;
import io.joshuasalcedo.schema.record.RecordQuery;
import io.joshuasalcedo.schema.record.RecordQuery.Op;

/** Filtering, sorting and paging records. */
class RecordQueryTest {

    private Engine engine;

    @BeforeEach
    void setUp() {
        engine = Engine.builder().build();
        engine.models().createModel(Model.entity("Tag").field(Field.text("name").identity().required()).build());
        engine.models().createModel(Model.entity("Facility")
                .field(Field.text("code").identity().required())
                .field(Field.text("name").required())
                .field(Field.integer("capacity"))
                .field(Field.decimal("rating"))
                .field(Field.date("opened"))
                .field(Field.choice("kind", "station", "depot"))
                .field(Field.model("tags", "tag").repeated())
                .build());
        for (String tag : List.of("north", "south", "busy")) {
            engine.create("tag", Map.of("name", tag));
        }
        engine.create("facility", Map.of("code", "f-1", "name", "North Station", "capacity", 120, "rating", "4.5",
                                         "opened", "2020-03-01", "kind", "station", "tags", List.of("north", "busy")));
        engine.create("facility", Map.of("code", "f-2", "name", "South Depot", "capacity", 80, "rating", "3.9",
                                         "opened", "2018-07-15", "kind", "depot", "tags", List.of("south")));
        engine.create("facility", Map.of("code", "f-3", "name", "Northgate Depot", "capacity", 200,
                                         "opened", "2023-01-10", "kind", "depot"));
    }

    private List<String> codes(RecordQuery.Builder query) {
        return engine.query(query.build()).records().stream().map(Record::id).toList();
    }

    @Test
    void noFiltersReturnsEveryRecordInIdOrder() {
        RecordPage page = engine.query(RecordQuery.of("facility").build());
        assertThat(page.records()).extracting(Record::id).containsExactly("f-1", "f-2", "f-3");
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.hasMore()).isFalse();
    }

    @Test
    void filtersAllHoldAndValuesAreConvertedToTheFieldsType() {
        assertThat(codes(RecordQuery.of("facility").where("capacity", Op.GTE, "100").where("kind", "depot")))
                .containsExactly("f-3");
        assertThat(codes(RecordQuery.of("facility").where("opened", Op.LT, "2021-01-01").sortBy("opened")))
                .containsExactly("f-2", "f-1");
        assertThat(codes(RecordQuery.of("facility").where("rating", Op.GT, 4))).containsExactly("f-1");
    }

    @Test
    void textSearchIgnoresCase() {
        assertThat(codes(RecordQuery.of("facility").where("name", Op.CONTAINS, "NORTH"))).containsExactly("f-1", "f-3");
        assertThat(codes(RecordQuery.of("facility").where("name", Op.STARTS_WITH, "south"))).containsExactly("f-2");
    }

    @Test
    void inPresentAbsentAndNe() {
        assertThat(codes(RecordQuery.of("facility").where("capacity", Op.IN, List.of(80, 200)))).containsExactly("f-2", "f-3");
        assertThat(codes(RecordQuery.of("facility").where("rating", Op.ABSENT, null))).containsExactly("f-3");
        assertThat(codes(RecordQuery.of("facility").where("rating", Op.PRESENT, null))).containsExactly("f-1", "f-2");
        // a record without a value matches NE
        assertThat(codes(RecordQuery.of("facility").where("rating", Op.NE, "4.5"))).containsExactly("f-2", "f-3");
    }

    @Test
    void aFilterOnAListMatchesAnyOfItsValues() {
        assertThat(codes(RecordQuery.of("facility").where("tags", "busy"))).containsExactly("f-1");
        assertThat(codes(RecordQuery.of("facility").where("tags", Op.ABSENT, null))).containsExactly("f-3");
    }

    @Test
    void sortsAndPages() {
        RecordQuery query = RecordQuery.of("facility").sortByDescending("capacity").page(1, 1).build();
        RecordPage page = engine.query(query);
        assertThat(page.records()).extracting(Record::id).containsExactly("f-1");
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.hasMore()).isTrue();
        // no value sorts last, both ways
        assertThat(codes(RecordQuery.of("facility").sortBy("rating"))).containsExactly("f-2", "f-1", "f-3");
        assertThat(codes(RecordQuery.of("facility").sortByDescending("rating"))).containsExactly("f-1", "f-2", "f-3");
    }

    @Test
    void everyMistakeIsReportedAtOnce() {
        RecordQuery bad = RecordQuery.of("facility")
                .where("nope", "x")
                .where("capacity", Op.GT, "lots")
                .where("capacity", Op.CONTAINS, "1")
                .where("kind", Op.IN, List.of())
                .sortBy("tags")
                .build();
        assertThatThrownBy(() -> engine.query(bad)).isInstanceOf(SchemaException.class)
                .satisfies(e -> assertThat(((SchemaException) e).problems()).extracting(SchemaProblem::path)
                        .containsExactly("query.filters[0].field", "query.filters[1].value", "query.filters[2].op",
                                         "query.filters[3].value", "query.sort[0].field"));
    }

    @Test
    void anUnknownModelIsNotFound() {
        assertThatThrownBy(() -> engine.query(RecordQuery.of("nothing").build()))
                .isInstanceOf(SchemaException.class)
                .extracting(e -> ((SchemaException) e).reason()).isEqualTo(SchemaException.Reason.NOT_FOUND);
    }
}

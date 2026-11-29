package io.joshuasalcedo.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.joshuasalcedo.schema.engine.Engine;
import io.joshuasalcedo.schema.record.Record;

/** Models that extend other models. */
class InheritanceTest {

    private Engine engine;

    @BeforeEach
    void setUp() {
        engine = Engine.builder().build();
        engine.models().createModels(List.of(
                Model.entity("Thing").field(Field.text("name").required()).field(Field.url("url"))
                        .invariant("size(value.name) > 1", "the name is too short").build(),
                Model.entity("Organization").parent("thing").field(Field.model("founder", "person")).build(),
                Model.entity("Person").parent("thing").field(Field.model("worksFor", "organization")).build(),
                Model.entity("Place").parent("thing").field(Field.text("address")).build(),
                Model.entity("LocalBusiness").parent("organization", "place").field(Field.text("openingHours"))
                        .build(),
                Model.valueObject("StructuredValue").build(),
                Model.valueObject("GeoCoordinates").parent("structured-value")
                        .field(Field.decimal("latitude").required()).field(Field.decimal("longitude").required())
                        .build(),
                Model.entity("Event").parent("thing").field(Field.model("location", "structured-value")).build()));
    }

    @Test
    void aModelHasItsParentsFieldsBeforeItsOwn() {
        assertThat(engine.models().schema().requireModel("person").fields()).extracting(Field::name)
                .containsExactly("name", "url", "worksFor");
        // a model as written keeps only its own
        assertThat(engine.models().getModel("person").orElseThrow().fields()).extracting(Field::name)
                .containsExactly("worksFor");
    }

    @Test
    void severalParentsShareAFieldOnce() {
        assertThat(engine.models().schema().requireModel("local-business").fields()).extracting(Field::name)
                .containsExactly("name", "url", "founder", "address", "openingHours");
    }

    @Test
    void recordsAreCheckedWithWhatTheyInherit() {
        assertThatThrownBy(() -> engine.create("person", Map.of("worksFor", "nobody")))
                .isInstanceOf(SchemaException.class)
                .satisfies(e -> assertThat(((SchemaException) e).problems()).extracting(SchemaProblem::path)
                        .contains("record.name"));
        assertThatThrownBy(() -> engine.create("person", Map.of("name", "A")))
                .isInstanceOf(SchemaException.class).hasMessageContaining("the name is too short");
    }

    @Test
    void aFieldHoldingAParentTakesASubtype() {
        Record shop = engine.create("local-business", Map.of("name", "Corner Shop"));
        Record ana = engine.create("person", Map.of("name", "Ana", "worksFor", shop.id()));
        assertThat(ana.values()).containsEntry("worksFor", shop.id());
        // and the shop cannot go while Ana works for it
        assertThatThrownBy(() -> engine.delete("local-business", shop.id()))
                .isInstanceOf(SchemaException.class)
                .extracting(e -> ((SchemaException) e).reason()).isEqualTo(SchemaException.Reason.IN_USE);
    }

    @Test
    @SuppressWarnings("unchecked")
    void anEmbeddedValueObjectSaysWhichSubtypeItIs() {
        Record event = engine.create("event", Map.of("name", "Launch", "location",
                                                     Map.of("@type", "geo-coordinates", "latitude", "14.5",
                                                            "longitude", "121.0")));
        assertThat((Map<String, Object>) event.values().get("location")).containsEntry("@type", "geo-coordinates")
                .containsKey("latitude");
        assertThatThrownBy(() -> engine.create("event", Map.of("name", "Party", "location",
                                                               Map.of("@type", "person"))))
                .isInstanceOf(SchemaException.class).hasMessageContaining("is not a kind of StructuredValue");
        assertThatThrownBy(() -> engine.create("event", Map.of("name", "Party", "location",
                                                               Map.of("@type", "geo-coordinates"))))
                .isInstanceOf(SchemaException.class).hasMessageContaining("latitude");
    }

    @Test
    void parentsMustExistBeOfTheSameKindAndNotGoRound() {
        assertThat(engine.models().check(Model.entity("Robot").parent("android").build()))
                .anyMatch(p -> p.message().contains("model 'android' was not found"));
        assertThat(engine.models().check(Model.valueObject("Money").parent("thing").build()))
                .anyMatch(p -> p.message().contains("extends only models of its own kind"));
        assertThat(engine.models().check(Model.entity("Thing").parent("person").field(Field.text("name")).build()))
                .anyMatch(p -> p.message().contains("that would go round"));
    }

    @Test
    void anInheritedFieldCannotBeDeclaredAgain() {
        assertThat(engine.models().check(Model.entity("Robot").parent("thing").field(Field.integer("name")).build()))
                .anyMatch(p -> p.message().contains("'name' is inherited from Thing"));
    }

    @Test
    void changingAParentIsRefusedWhenAChildWouldBreak() {
        Model thing = engine.models().getModel("thing").orElseThrow();
        Model clash = thing.toBuilder().field(Field.text("worksFor")).build();
        assertThatThrownBy(() -> engine.models().updateModel(clash))
                .isInstanceOf(SchemaException.class)
                .satisfies(e -> assertThat(((SchemaException) e).problems())
                        .anyMatch(p -> p.path().startsWith("models[person]")));
    }

    @Test
    void aParentInUseCannotBeDeleted() {
        assertThatThrownBy(() -> engine.models().deleteModel("place"))
                .isInstanceOf(SchemaException.class).hasMessageContaining("local-business");
    }

    @Test
    void isAAndDescendants() {
        Schema schema = engine.models().schema();
        assertThat(schema.isA("local-business", "thing")).isTrue();
        assertThat(schema.isA("thing", "person")).isFalse();
        assertThat(schema.descendants("organization")).containsExactly("organization", "local-business");
    }
}

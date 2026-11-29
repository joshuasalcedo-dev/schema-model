package io.joshuasalcedo.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.application.Assistance;
import io.joshuasalcedo.schema.engine.Engine;
import io.joshuasalcedo.schema.port.out.ModelAssistant;

/** The AI port: suggestions come back checked and are saved only when applied. */
class AssistanceTest {

    /** Stands in for an AI: answers with fixed drafts. */
    private static final class FakeAssistant implements ModelAssistant {
        @Override
        public Draft draft(String description, Schema schema) {
            return new Draft(List.of(Model.entity("Bike").field(Field.text("code").identity().required())
                                             .field(Field.decimal("hourlyRate").required()).build()),
                             List.of(Action.named("Retire").on("bike").require("true").build()),
                             List.of(), List.of(), "a bike with an hourly rate");
        }

        @Override
        public Draft improve(Model model, String instruction, Schema schema) {
            return Draft.of("pointed to a model that does not exist",
                            model.toBuilder().field(Field.model("dock", "dock")).build());
        }

        @Override
        public String explain(Model model, Schema schema) {
            return model.displayName() + " has " + model.fields().size() + " fields";
        }
    }

    @Test
    void aDraftIsCheckedAndSavedOnlyWhenApplied() {
        Engine engine = Engine.builder().assistant(new FakeAssistant()).build();
        Assistance.Checked draft = engine.assistance().draft("bike rental");
        assertThat(draft.valid()).isTrue();
        assertThat(engine.models().getModel("bike")).isEmpty();
        engine.assistance().apply(draft);
        assertThat(engine.models().getModel("bike")).isPresent();
        assertThat(engine.action("Retire")).isPresent();
        assertThat(engine.assistance().explain("bike")).isEqualTo("Bike has 2 fields");
    }

    @Test
    void aBadSuggestionComesBackWithItsProblemsAndCannotBeApplied() {
        Engine engine = Engine.builder().assistant(new FakeAssistant()).build();
        engine.assistance().apply(engine.assistance().draft("bike rental"));
        Assistance.Checked change = engine.assistance().improve("bike", "add the dock it sits in");
        assertThat(change.problems()).anyMatch(p -> p.message().contains("model 'dock' was not found"));
        assertThatThrownBy(() -> engine.assistance().apply(change)).hasMessageContaining("problem");
    }

    @Test
    void withoutAnAssistantEveryAnswerSaysSo() {
        Engine engine = Engine.builder().build();
        assertThat(engine.assistance().draft("anything").draft().notes()).contains("No AI assistant is configured");
    }
}

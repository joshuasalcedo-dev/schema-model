package io.joshuasalcedo.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.joshuasalcedo.schema.Lifecycle.Phase;
import io.joshuasalcedo.schema.Lifecycle.State;
import io.joshuasalcedo.schema.Lifecycle.Transition;
import io.joshuasalcedo.schema.SchemaException.Reason;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.engine.Engine;
import io.joshuasalcedo.schema.record.Record;

/** Lifecycles on records: the state field, transitions, and what they refuse. */
class RecordLifecycleTest {

    private final List<String> events = new ArrayList<>();
    private Engine engine;

    @BeforeEach
    void setUp() {
        engine = Engine.builder().events(e -> events.add(e.name() + ":" + e.action())).build();
        engine.models().saveLifecycle(Lifecycle.named("Facility lifecycle").id("facility-lifecycle")
                .state(State.of("active", "Active", Phase.ACTIVE).asInitial())
                .state(State.of("under_maintenance", "Under maintenance", Phase.ON_HOLD))
                .state(State.of("decommissioned", "Decommissioned", Phase.RETIRED).asTerminal())
                .transition(Transition.of("start_maintenance", "Start maintenance", "under_maintenance", "active")
                                    .requires("maintenanceReason"))
                .transition(Transition.of("finish_maintenance", "Finish maintenance", "active", "under_maintenance"))
                .transition(Transition.of("decommission", "Decommission", "decommissioned", "active",
                                          "under_maintenance")
                                    .when("record.openOrders == 0")
                                    .emits("facility.decommissioned"))
                .build());
        engine.models().createModel(Model.entity("Facility")
                .field(Field.text("code").identity().required())
                .field(Field.state("status", "facility-lifecycle"))
                .field(Field.text("maintenanceReason"))
                .field(Field.integer("openOrders"))
                .build());
    }

    private Record station() {
        return engine.create("facility", Map.of("code", "f-1", "openOrders", 0));
    }

    @Test
    void aNewRecordStartsInTheInitialState() {
        assertThat(station().values()).containsEntry("status", "active");
    }

    @Test
    void aNewRecordCannotStartElsewhere() {
        assertThatThrownBy(() -> engine.create("facility", Map.of("code", "f-2", "status", "decommissioned")))
                .isInstanceOf(SchemaException.class).hasMessageContaining("starts in 'Active'");
    }

    @Test
    void theStateIsOneOfTheLifecyclesStates() {
        assertThatThrownBy(() -> engine.create("facility", Map.of("code", "f-2", "status", "flying")))
                .isInstanceOf(SchemaException.class).hasMessageContaining("is not a state of Facility lifecycle");
    }

    @Test
    void anUpdateCannotChangeTheState() {
        station();
        assertThatThrownBy(() -> engine.update("facility", "f-1", Map.of("status", "under_maintenance"), 0))
                .isInstanceOf(SchemaException.class)
                .hasMessageContaining("changes only through a transition ('start_maintenance')");
        // other fields still change, and the state stays
        assertThat(engine.update("facility", "f-1", Map.of("openOrders", 3), 0).values())
                .containsEntry("status", "active").containsEntry("openOrders", 3L);
    }

    @Test
    void aTransitionMovesTheRecordAndFillsInFieldsInTheSameSave() {
        station();
        events.clear();
        Record moved = engine.transition("facility", "f-1", "start_maintenance",
                                         Map.of("maintenanceReason", "roof leak"), 1);
        assertThat(moved.values()).containsEntry("status", "under_maintenance")
                .containsEntry("maintenanceReason", "roof leak");
        assertThat(moved.version()).isEqualTo(2);
        assertThat(events).containsExactly("facility.updated:start_maintenance");
    }

    @Test
    void aTransitionNeedsItsRequiredFields() {
        station();
        assertThatThrownBy(() -> engine.transition("facility", "f-1", "start_maintenance", null, 0))
                .isInstanceOf(SchemaException.class)
                .satisfies(e -> assertThat(((SchemaException) e).problems())
                        .anyMatch(p -> p.path().equals("record.maintenanceReason")));
    }

    @Test
    void aTransitionMustStartFromTheRecordsState() {
        station();
        assertThatThrownBy(() -> engine.transition("facility", "f-1", "finish_maintenance", null, 0))
                .isInstanceOf(SchemaException.class)
                .hasMessageContaining("cannot start from 'Active'")
                .extracting(e -> ((SchemaException) e).reason()).isEqualTo(Reason.RULE_FAILED);
    }

    @Test
    void aTransitionsConditionMustHold() {
        engine.create("facility", Map.of("code", "f-1", "openOrders", 2));
        assertThatThrownBy(() -> engine.transition("facility", "f-1", "decommission", null, 0))
                .isInstanceOf(SchemaException.class).hasMessageContaining("is not allowed now");
        assertThat(engine.transitions("facility", "f-1")).extracting(Transition::code)
                .containsExactly("start_maintenance");
    }

    @Test
    void aTransitionPublishesItsEventAndARetiredRecordNoLongerChanges() {
        station();
        events.clear();
        engine.transition("facility", "f-1", "decommission", null, 0);
        assertThat(events).containsExactly("facility.updated:decommission", "facility.decommissioned:decommission");
        assertThat(engine.transitions("facility", "f-1")).isEmpty();
        assertThatThrownBy(() -> engine.update("facility", "f-1", Map.of("openOrders", 1), 0))
                .isInstanceOf(SchemaException.class).hasMessageContaining("nothing about it changes any more");
    }

    @Test
    void anUnknownTransitionIsNotFound() {
        station();
        assertThatThrownBy(() -> engine.transition("facility", "f-1", "explode", null, 0))
                .isInstanceOf(SchemaException.class)
                .extracting(e -> ((SchemaException) e).reason()).isEqualTo(Reason.NOT_FOUND);
    }

    @Test
    void aStaleVersionIsAConflict() {
        station();
        engine.update("facility", "f-1", Map.of("openOrders", 1), 1);
        assertThatThrownBy(() -> engine.transition("facility", "f-1", "decommission", null, 1))
                .isInstanceOf(SchemaException.class)
                .extracting(e -> ((SchemaException) e).reason()).isEqualTo(Reason.CONFLICT);
    }

    @Test
    void anActionCannotSetTheState() {
        assertThatThrownBy(() -> engine.defineAction(Action.named("Retire").on("facility")
                                                             .set("status", "'decommissioned'").build()))
                .isInstanceOf(SchemaException.class).hasMessageContaining("changes only through a transition");
    }

    @Test
    void aLifecycleInUseCannotBeDeletedNorLoseAStateRecordsAreIn() {
        station();
        assertThatThrownBy(() -> engine.models().deleteLifecycle("facility-lifecycle"))
                .isInstanceOf(SchemaException.class)
                .extracting(e -> ((SchemaException) e).reason()).isEqualTo(Reason.IN_USE);
        Lifecycle smaller = Lifecycle.named("Facility lifecycle").id("facility-lifecycle")
                .state(State.of("open", "Open", Phase.ACTIVE).asInitial()).build();
        assertThatThrownBy(() -> engine.models().saveLifecycle(smaller))
                .isInstanceOf(SchemaException.class).hasMessageContaining("facility/f-1 is in 'active'");
    }

    @Test
    void aModelHasAtMostOneStateFieldAndOnlyEntitiesHaveOne() {
        Model two = Model.entity("Asset").field(Field.text("tag").identity().required())
                .field(Field.state("status", "facility-lifecycle"))
                .field(Field.state("phase", "facility-lifecycle")).build();
        assertThat(engine.models().check(two)).anyMatch(p -> p.message().contains("at most one state field"));
        Model vo = Model.valueObject("Stage").field(Field.state("status", "facility-lifecycle")).build();
        assertThat(engine.models().check(vo)).anyMatch(p -> p.message().contains("only entities have a lifecycle"));
        Model missing = Model.entity("Thing").field(Field.state("status", "nope")).build();
        assertThat(engine.models().check(missing)).anyMatch(p -> p.message().contains("lifecycle 'nope' was not found"));
    }
}

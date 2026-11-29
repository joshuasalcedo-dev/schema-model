package io.joshuasalcedo.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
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
import io.joshuasalcedo.schema.port.out.RecordEvents.RecordEvent;
import io.joshuasalcedo.schema.record.Record;
import io.joshuasalcedo.schema.record.RecordCheck;

/** Conditional, unique, immutable, default, computed and equality rules, and invariants that warn or look further. */
class BusinessRulesTest {

    private final List<RecordEvent> events = new ArrayList<>();
    private Engine engine;

    @BeforeEach
    void setUp() {
        engine = Engine.builder().events(events::add)
                .clock(Clock.fixed(Instant.parse("2026-11-25T08:00:00Z"), ZoneOffset.UTC)).build();
        engine.models().saveLifecycle(Lifecycle.named("Ticket lifecycle").id("ticket-lifecycle")
                .state(State.of("open", "Open", Phase.ACTIVE).asInitial())
                .state(State.of("closed", "Closed", Phase.DONE))
                .transition(Transition.of("close", "Close", "closed", "open"))
                .build());
        engine.models().createModels(List.of(
                Model.entity("Customer")
                        .field(Field.text("id").identity().required())
                        .field(Field.email("email").required().unique())
                        .field(Field.text("firstName").required())
                        .field(Field.text("lastName").required())
                        .field(Field.date("birthDate"))
                        .field(Field.text("taxNumber").immutable())
                        .field(Field.decimal("creditLimit").defaultValue("1000.0"))
                        .equalBy("firstName", "lastName", "birthDate")
                        .build(),
                Model.valueObject("Line")
                        .field(Field.integer("quantity").required())
                        .field(Field.decimal("unitPrice").required())
                        .field(Field.decimal("amount").scale(2).computed("double(value.quantity) * value.unitPrice"))
                        .build(),
                Model.entity("Order")
                        .field(Field.text("number").identity().required())
                        .field(Field.model("customer", "customer").required())
                        .field(Field.date("placedOn").defaultValue("today"))
                        .field(Field.model("lines", "line").repeated())
                        .field(Field.decimal("total").scale(2)
                                       .computed("value.lines.map(l, l.amount).exists(x, true) ? "
                                                 + "SUM(value.lines.map(l, l.amount)) : 0.0"))
                        .field(Field.choice("status", "draft", "cancelled"))
                        .field(Field.text("cancelReason").requiredWhen("value.status == 'cancelled'"))
                        .invariant(Invariant.of("value.total <= linked.customer.creditLimit", "over the credit limit")
                                           .asWarning())
                        .build(),
                Model.entity("Ticket")
                        .field(Field.text("code").identity().required())
                        .field(Field.state("status", "ticket-lifecycle"))
                        .field(Field.text("summary").readOnlyWhen("phase == 'DONE'"))
                        .field(Field.text("resolution"))
                        .invariant(Invariant.of("has(value.resolution)", "a closed ticket needs a resolution")
                                           .when("phase == 'DONE'"))
                        .build()));
        engine.create("customer", Map.of("id", "c-1", "email", "ana@example.com", "firstName", "Ana",
                                         "lastName", "Cruz", "taxNumber", "T-1"));
    }

    private static Map<String, Object> line(int quantity, String price) {
        return Map.of("quantity", quantity, "unitPrice", price);
    }

    @Test
    void defaultsFillWhatANewRecordWasNotGiven() {
        assertThat(engine.get("customer", "c-1").orElseThrow().values().get("creditLimit"))
                .isEqualTo(new BigDecimal("1000.0"));
        Record order = engine.create("order", Map.of("number", "o-1", "customer", "c-1"));
        assertThat(order.values()).containsEntry("placedOn", LocalDate.parse("2026-11-25"));
    }

    @Test
    void computedFieldsAreMadeOnEverySaveAndCannotBeGiven() {
        Record order = engine.create("order", Map.of("number", "o-1", "customer", "c-1",
                                                     "lines", List.of(line(2, "10.25"), line(1, "5"))));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) order.values().get("lines");
        assertThat(lines.getFirst()).containsEntry("amount", new BigDecimal("20.50"));
        assertThat(order.values()).containsEntry("total", new BigDecimal("25.50"));

        Record changed = engine.update("order", "o-1", Map.of("lines", List.of(line(1, "1"))), 0);
        assertThat(changed.values()).containsEntry("total", new BigDecimal("1.00"));
        assertThatThrownBy(() -> engine.update("order", "o-1", Map.of("total", 99), 0))
                .isInstanceOf(SchemaException.class).hasMessageContaining("is computed; it cannot be given");
        assertThatThrownBy(() -> engine.defineAction(Action.named("Fudge").on("order").set("total", "1.0").build()))
                .isInstanceOf(SchemaException.class).hasMessageContaining("is computed");
    }

    @Test
    void aFieldCanBeRequiredOnlyWhenAConditionHolds() {
        engine.create("order", Map.of("number", "o-1", "customer", "c-1", "status", "draft"));
        assertThatThrownBy(() -> engine.update("order", "o-1", Map.of("status", "cancelled"), 0))
                .isInstanceOf(SchemaException.class)
                .hasMessageContaining("cancelReason is required when value.status == 'cancelled'");
        engine.update("order", "o-1", Map.of("status", "cancelled", "cancelReason", "changed my mind"), 0);
    }

    @Test
    void uniqueFieldsAndEqualityKeepDuplicatesOut() {
        assertThatThrownBy(() -> engine.create("customer", Map.of("id", "c-2", "email", "ana@example.com",
                                                                  "firstName", "Ann", "lastName", "Lee")))
                .isInstanceOf(SchemaException.class)
                .hasMessageContaining("'ana@example.com' is already used by customer/c-1")
                .extracting(e -> ((SchemaException) e).reason()).isEqualTo(Reason.ALREADY_EXISTS);
        assertThatThrownBy(() -> engine.create("customer", Map.of("id", "c-2", "email", "other@example.com",
                                                                  "firstName", "Ana", "lastName", "Cruz")))
                .isInstanceOf(SchemaException.class)
                .hasMessageContaining("the same Customer as customer/c-1 (equal firstName, lastName, birthDate)");
        // a different birth date makes a different person
        engine.create("customer", Map.of("id", "c-2", "email", "other@example.com", "firstName", "Ana",
                                         "lastName", "Cruz", "birthDate", "1990-01-01"));
        // and a record does not clash with itself
        engine.update("customer", "c-1", Map.of("lastName", "Cruz"), 0);
    }

    @Test
    void immutableFieldsKeepTheirValueOnceSet() {
        assertThatThrownBy(() -> engine.update("customer", "c-1", Map.of("taxNumber", "T-2"), 0))
                .isInstanceOf(SchemaException.class).hasMessageContaining("taxNumber cannot change once it is set");
        engine.create("customer", Map.of("id", "c-3", "email", "b@example.com", "firstName", "B", "lastName", "C"));
        engine.update("customer", "c-3", Map.of("taxNumber", "T-3"), 0); // unset until now: may be set once
    }

    @Test
    void readOnlyWhenAndConditionalInvariantsFollowTheLifecycle() {
        engine.create("ticket", Map.of("code", "t-1", "summary", "printer jammed"));
        assertThatThrownBy(() -> engine.transition("ticket", "t-1", "close", Map.of(), 0))
                .isInstanceOf(SchemaException.class).hasMessageContaining("a closed ticket needs a resolution");
        engine.transition("ticket", "t-1", "close", Map.of("resolution", "cleared the paper"), 0);
        assertThatThrownBy(() -> engine.update("ticket", "t-1", Map.of("summary", "something else"), 0))
                .isInstanceOf(SchemaException.class).hasMessageContaining("summary cannot change while phase == 'DONE'");
    }

    @Test
    void aWarningSavesAndIsReportedAndCanReadLinkedRecords() {
        events.clear();
        Record order = engine.create("order", Map.of("number", "o-1", "customer", "c-1",
                                                     "lines", List.of(line(3, "500"))));
        assertThat(order.values()).containsEntry("total", new BigDecimal("1500.00"));
        assertThat(events.getFirst().warnings()).containsExactly("record: over the credit limit");
    }

    @Test
    void checkSaysWhatASaveWouldWithoutSaving() {
        RecordCheck bad = engine.check("customer", null, Map.of("id", "c-9", "email", "nope"));
        assertThat(bad.valid()).isFalse();
        assertThat(bad.problems()).extracting(SchemaProblem::path).contains("record.email", "record.firstName");
        RecordCheck warned = engine.check("order", null, Map.of("number", "o-9", "customer", "c-1",
                                                                "lines", List.of(line(5, "500"))));
        assertThat(warned.valid()).isTrue();
        assertThat(warned.warnings()).hasSize(1);
        assertThat(engine.get("order", "o-9")).isEmpty();
        Map<String, Object> change = new HashMap<>();
        change.put("taxNumber", "T-9");
        assertThat(engine.check("customer", "c-1", change).problems()).hasSize(1);
    }

    @Test
    void rulesAreCheckedWhenTheModelIsSaved() {
        Model bad = Model.entity("Bad")
                .field(Field.text("a").identity().required().computed("'x'"))
                .field(Field.text("b").requiredWhen("value.a ==="))
                .field(Field.text("c").repeated().unique())
                .equalBy("nope")
                .build();
        assertThat(engine.models().check(bad)).extracting(SchemaProblem::message)
                .anyMatch(m -> m.contains("an identity field is given, not computed"))
                .anyMatch(m -> m.contains("requiredWhen"))
                .anyMatch(m -> m.contains("a list of values cannot be unique"))
                .anyMatch(m -> m.contains("'nope' is not a field of Bad"));
    }
}

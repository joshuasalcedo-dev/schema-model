package io.joshuasalcedo.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.action.Reaction;
import io.joshuasalcedo.schema.engine.Engine;
import io.joshuasalcedo.schema.port.out.RecordEvents.RecordEvent;
import io.joshuasalcedo.schema.record.Record;
import io.joshuasalcedo.schema.record.RecordQuery;

/** Processes as data: when something happens, create, change, delete, run or tell. */
class ReactionTest {

    private final List<RecordEvent> events = new ArrayList<>();
    private Engine engine;

    @BeforeEach
    void setUp() {
        engine = Engine.builder().events(events::add).build();
        engine.models().createModels(List.of(
                Model.entity("Customer").field(Field.text("id").identity().required())
                        .field(Field.choice("tier", "basic", "gold")).field(Field.integer("orders").defaultValue("0"))
                        .build(),
                Model.entity("Account").field(Field.model("owner", "customer").required())
                        .field(Field.decimal("limit")).build(),
                Model.entity("Order").field(Field.text("number").identity().required())
                        .field(Field.model("customer", "customer").required()).build(),
                Model.entity("Note").field(Field.text("text").required()).build()));
        engine.defineAction(Action.named("Upgrade").on("customer").set("tier", "'gold'").emit("customer.upgraded").build());
    }

    @Test
    void whenACustomerIsCreatedAnAccountIsOpened() {
        engine.defineReaction(Reaction.named("OpenAccount").on("customer.created").when("after.tier == 'gold'")
                                      .create("account", Map.of("owner", "id", "limit", "5000.0")).build());
        engine.create("customer", Map.of("id", "c-1", "tier", "basic"));
        engine.create("customer", Map.of("id", "c-2", "tier", "gold"));
        List<Record> accounts = engine.list("account");
        assertThat(accounts).hasSize(1);
        assertThat(accounts.getFirst().values()).containsEntry("owner", "c-2");
    }

    @Test
    void anOrderCountsOnItsCustomerAndAFifthOrderUpgradesThem() {
        engine.defineReaction(Reaction.named("CountOrders").on("order.created")
                                      .update("customer", "after.customer", Map.of("orders", "0")) // placeholder, replaced below
                                      .build());
        // the count needs the customer's current value: read it through a run of an action instead
        engine.removeReaction("CountOrders");
        engine.defineAction(Action.named("CountOrder").on("customer").set("orders", "record.orders + 1").build());
        engine.defineReaction(Reaction.named("CountOrders").on("order.created")
                                      .run("CountOrder", "after.customer", Map.of()).build());
        engine.defineReaction(Reaction.named("UpgradeLoyal").on("customer.updated")
                                      .when("after.orders >= 5 && after.tier != 'gold'")
                                      .run("Upgrade", "id", Map.of()).build());
        engine.defineReaction(Reaction.named("Thank").on("customer.upgraded")
                                      .create("note", Map.of("text", "'thanks, ' + id")).build());
        engine.create("customer", Map.of("id", "c-1", "tier", "basic"));
        for (int i = 1; i <= 5; i++) {
            engine.create("order", Map.of("number", "o-" + i, "customer", "c-1"));
        }
        assertThat(engine.get("customer", "c-1").orElseThrow().values())
                .containsEntry("orders", 5L).containsEntry("tier", "gold");
        assertThat(engine.list("note")).extracting(r -> r.values().get("text")).containsExactly("thanks, c-1");
    }

    @Test
    void deletingACustomerDeletesTheirOrdersFirstIsNotPossibleButNotesCanGo() {
        engine.defineReaction(Reaction.named("Tidy").on("note.created").when("after.text == 'temporary'")
                                      .delete("note", "id").build());
        engine.create("note", Map.of("text", "temporary"));
        engine.create("note", Map.of("text", "keep"));
        assertThat(engine.list("note")).extracting(r -> r.values().get("text")).containsExactly("keep");
    }

    @Test
    void aFailingReactionDoesNotUndoTheChangeAndSaysWhy() {
        engine.defineReaction(Reaction.named("Broken").on("customer.created")
                                      .update("customer", "'nobody'", Map.of("tier", "'gold'")).build());
        engine.create("customer", Map.of("id", "c-1"));
        assertThat(engine.get("customer", "c-1")).isPresent();
        assertThat(events).anyMatch(e -> e.name().equals("reaction.failed") && e.action().equals("Broken")
                                         && e.warnings().getFirst().contains("customer/nobody was not found"));
    }

    @Test
    void aLoopIsStopped() {
        engine.defineReaction(Reaction.named("Echo").on("note.created")
                                      .create("note", Map.of("text", "'echo'")).build());
        engine.create("note", Map.of("text", "hello"));
        assertThat(engine.query(RecordQuery.of("note").build()).total()).isEqualTo(Reaction.MAX_DEPTH + 1);
        assertThat(events).anyMatch(e -> e.name().equals("reaction.failed")
                                         && e.warnings().getFirst().contains("stopped (a loop?)"));
    }

    @Test
    void aReactionIsCheckedWhenItIsDefined() {
        assertThatThrownBy(() -> engine.defineReaction(Reaction.named("Bad").on("customer.created")
                                                               .when("after.tier ===")
                                                               .create("nothing", Map.of())
                                                               .update("customer", "", Map.of("wings", "1"))
                                                               .run("Fly", "id", Map.of()).build()))
                .isInstanceOf(SchemaException.class)
                .satisfies(e -> assertThat(((SchemaException) e).problems()).extracting(SchemaProblem::path)
                        .contains("reaction.condition", "reaction.effects[0].model", "reaction.effects[1].id",
                                  "reaction.effects[1].changes.wings", "reaction.effects[2].action"));
    }
}

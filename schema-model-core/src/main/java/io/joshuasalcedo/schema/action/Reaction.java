package io.joshuasalcedo.schema.action;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What happens when something happens: when a record event is published (a create, update, delete, transition or an
 * action's own event) and a condition holds, the engine carries out the effects. A process written as data.
 * <pre>{@code
 * Reaction.named("OpenAccountForGoldCustomers")
 *         .on("customer.created")
 *         .when("after.tier == 'gold'")
 *         .create("account", Map.of("owner", "id", "openedOn", "today", "limit", "5000"))
 *         .emit("account.opened")
 *         .build();
 * }</pre>
 * Expressions are CEL over {@code event} (its name), {@code id} (the record's ID), {@code before} and {@code after}
 * (its values before and after the change; empty when it was created or deleted), {@code record} ({@code after}, or
 * {@code before} for a delete), {@code today} and {@code now}.
 * <p>
 * Reactions run after the change is saved, in the order they were defined, and their own changes can set off other
 * reactions (to a depth of {@value #MAX_DEPTH}, so a loop stops). A reaction whose effect is refused does not undo the
 * change that set it off: its remaining effects are skipped and {@code reaction.failed} is published with the reason.
 *
 * @param name        unique name, as an action's
 * @param description what it is for
 * @param on          the event it listens to, e.g. {@code customer.created}, {@code order.updated},
 *                    {@code facility.decommissioned}
 * @param condition   CEL that must be true for it to run, or empty for always
 * @param effects     what it does, in order
 */
public record Reaction(String name, String description, String on, String condition, List<Effect> effects) {

    /** How deep reactions may set off reactions before the engine stops them. */
    public static final int MAX_DEPTH = 8;

    /** One thing a reaction does. Value expressions are CEL; the results are checked like any input. */
    public sealed interface Effect {

        /**
         * Creates a record.
         *
         * @param model  the entity model
         * @param values field -> CEL giving its value
         */
        record Create(String model, Map<String, String> values) implements Effect {
            /** Copies the values. */
            public Create {
                values = Map.copyOf(values);
            }
        }

        /**
         * Changes a record.
         *
         * @param model   the entity model
         * @param id      CEL giving the record's ID, e.g. {@code after.customer}
         * @param changes field -> CEL giving its new value (null clears it)
         */
        record Update(String model, String id, Map<String, String> changes) implements Effect {
            /** Copies the changes. */
            public Update {
                changes = Map.copyOf(changes);
            }
        }

        /**
         * Deletes a record.
         *
         * @param model the entity model
         * @param id    CEL giving the record's ID
         */
        record Delete(String model, String id) implements Effect {
        }

        /**
         * Runs an action.
         *
         * @param action the action's name
         * @param id     CEL giving the ID of the record it runs on; empty for an action that creates one
         * @param input  input field -> CEL giving its value
         */
        record Run(String action, String id, Map<String, String> input) implements Effect {
            /** Copies the input. */
            public Run {
                id = Objects.requireNonNullElse(id, "");
                input = Map.copyOf(input);
            }
        }

        /**
         * Publishes an event about the record that set the reaction off (which may set off other reactions).
         *
         * @param event the event's name
         */
        record Emit(String event) implements Effect {
        }
    }

    /** Fills in empty text and copies the effects. */
    public Reaction {
        name = Objects.requireNonNullElse(name, "");
        description = Objects.requireNonNullElse(description, "");
        on = Objects.requireNonNullElse(on, "");
        condition = Objects.requireNonNullElse(condition, "");
        effects = effects == null ? List.of() : List.copyOf(effects);
    }

    /**
     * Starts a reaction.
     *
     * @param name its unique name
     * @return a builder
     */
    public static Builder named(String name) {
        return new Builder(name);
    }

    /** Builds a {@link Reaction}; it is checked when it is defined. */
    public static final class Builder {
        private final String name;
        private String description = "";
        private String on = "";
        private String condition = "";
        private final List<Effect> effects = new ArrayList<>();

        private Builder(String name) {
            this.name = name;
        }

        /**
         * @param description what it is for
         * @return this builder
         */
        public Builder description(String description) {
            this.description = description;
            return this;
        }

        /**
         * @param event the event it listens to, e.g. {@code customer.created}
         * @return this builder
         */
        public Builder on(String event) {
            this.on = event;
            return this;
        }

        /**
         * @param condition CEL that must be true for it to run
         * @return this builder
         */
        public Builder when(String condition) {
            this.condition = condition;
            return this;
        }

        /**
         * Creates a record.
         *
         * @param model  the entity model
         * @param values field -> CEL
         * @return this builder
         */
        public Builder create(String model, Map<String, String> values) {
            effects.add(new Effect.Create(model, new LinkedHashMap<>(values)));
            return this;
        }

        /**
         * Changes a record.
         *
         * @param model   the entity model
         * @param id      CEL giving its ID
         * @param changes field -> CEL
         * @return this builder
         */
        public Builder update(String model, String id, Map<String, String> changes) {
            effects.add(new Effect.Update(model, id, new LinkedHashMap<>(changes)));
            return this;
        }

        /**
         * Deletes a record.
         *
         * @param model the entity model
         * @param id    CEL giving its ID
         * @return this builder
         */
        public Builder delete(String model, String id) {
            effects.add(new Effect.Delete(model, id));
            return this;
        }

        /**
         * Runs an action.
         *
         * @param action the action's name
         * @param id     CEL giving the record's ID; empty for an action that creates one
         * @param input  input field -> CEL
         * @return this builder
         */
        public Builder run(String action, String id, Map<String, String> input) {
            effects.add(new Effect.Run(action, id, new LinkedHashMap<>(input)));
            return this;
        }

        /**
         * Publishes an event.
         *
         * @param event its name
         * @return this builder
         */
        public Builder emit(String event) {
            effects.add(new Effect.Emit(event));
            return this;
        }

        /** @return the reaction */
        public Reaction build() {
            return new Reaction(name, description, on, condition, effects);
        }
    }
}

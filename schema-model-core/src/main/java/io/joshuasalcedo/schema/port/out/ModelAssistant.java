package io.joshuasalcedo.schema.port.out;

import java.util.List;
import io.joshuasalcedo.schema.Lifecycle;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.Taxonomy;
import io.joshuasalcedo.schema.action.Action;

/**
 * Outbound port: an AI that helps design models. Implement it over the AI service you use (a language model given
 * the schema as context) and hand it to {@code Engine.builder().assistant(...)}; the library ships no adapter, only
 * {@link #none()}.
 * <p>
 * What it returns is a suggestion, never applied by itself: {@link io.joshuasalcedo.schema.application.Assistance}
 * checks every drafted model and action against the schema's rules and returns the problems with it, and the caller
 * decides what to create. So an adapter only has to turn the AI's answer into these types; it does not check them.
 */
public interface ModelAssistant {

    /**
     * What the assistant suggests.
     *
     * @param models      models to create or, with an existing ID, to replace
     * @param actions     actions to define
     * @param lifecycles  lifecycles to save
     * @param taxonomies  taxonomies to save
     * @param notes       the assistant's explanation in plain words: what it made and why, what it left open
     */
    record Draft(List<Model> models, List<Action> actions, List<Lifecycle> lifecycles, List<Taxonomy> taxonomies,
                 String notes) {

        /** Copies the lists; null becomes empty. */
        public Draft {
            models = models == null ? List.of() : List.copyOf(models);
            actions = actions == null ? List.of() : List.copyOf(actions);
            lifecycles = lifecycles == null ? List.of() : List.copyOf(lifecycles);
            taxonomies = taxonomies == null ? List.of() : List.copyOf(taxonomies);
            notes = notes == null ? "" : notes;
        }

        /**
         * A draft of models only.
         *
         * @param notes  the explanation
         * @param models the models
         * @return the draft
         */
        public static Draft of(String notes, Model... models) {
            return new Draft(List.of(models), List.of(), List.of(), List.of(), notes);
        }
    }

    /**
     * Drafts what a business needs from a description of it: "we rent out bikes by the hour; customers pay a deposit
     * that is returned when the bike comes back undamaged".
     *
     * @param description the business, or the part of it to model, in plain words
     * @param schema      what exists already, for the assistant to reuse and stay consistent with
     * @return the suggestion
     */
    Draft draft(String description, Schema schema);

    /**
     * Changes a model as asked: "add a deposit, required, in pesos", "split the address into its parts".
     *
     * @param model       the model as it is
     * @param instruction what to change, in plain words
     * @param schema      the schema it is part of
     * @return the suggestion, usually the changed model (and anything new it needs)
     */
    Draft improve(Model model, String instruction, Schema schema);

    /**
     * Explains a model to someone who does not read code: what it holds, its rules, how it relates to others.
     *
     * @param model  the model
     * @param schema the schema it is part of
     * @return the explanation
     */
    String explain(Model model, Schema schema);

    /**
     * No assistant: every call says that none is configured.
     *
     * @return an assistant that does nothing
     */
    static ModelAssistant none() {
        return new ModelAssistant() {
            private static final String NONE = "No AI assistant is configured; give one to Engine.builder().assistant(...)";

            @Override
            public Draft draft(String description, Schema schema) {
                return Draft.of(NONE);
            }

            @Override
            public Draft improve(Model model, String instruction, Schema schema) {
                return Draft.of(NONE);
            }

            @Override
            public String explain(Model model, Schema schema) {
                return NONE;
            }
        };
    }
}

package io.joshuasalcedo.schema.application;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import io.joshuasalcedo.schema.Lifecycle;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.SchemaProblem;
import io.joshuasalcedo.schema.SchemaValidator;
import io.joshuasalcedo.schema.Taxonomy;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.action.ActionValidator;
import io.joshuasalcedo.schema.action.Expressions;
import io.joshuasalcedo.schema.port.in.ModelDesign;
import io.joshuasalcedo.schema.port.out.ModelAssistant;
import io.joshuasalcedo.schema.port.out.ModelAssistant.Draft;

/**
 * Asks the {@link ModelAssistant} and checks what it suggests, so an AI's answer is never taken on trust: every
 * drafted model, lifecycle, taxonomy and action is checked against the schema as it would be with the draft in it,
 * and the problems come back with the draft. Nothing is saved until {@link #apply} is called.
 * <pre>{@code
 * Assistance.Checked draft = engine.assistance().draft("we rent out bikes by the hour ...");
 * if (draft.valid()) {
 *     engine.assistance().apply(draft);
 * } else {
 *     draft.problems().forEach(System.out::println);   // or ask the assistant to fix them
 * }
 * }</pre>
 */
public final class Assistance {

    /**
     * A suggestion and everything wrong with it.
     *
     * @param draft    what the assistant suggested
     * @param problems every problem with it, each with a path; empty when it can be applied as it is
     */
    public record Checked(Draft draft, List<SchemaProblem> problems) {

        /** Copies the problems. */
        public Checked {
            problems = List.copyOf(problems);
        }

        /** @return true when there is nothing wrong with the draft */
        public boolean valid() {
            return problems.isEmpty();
        }
    }

    private final ModelDesign models;
    private final ModelAssistant assistant;
    private final Set<String> handlers;
    private final ActionSink actions;

    /** Where checked actions go when a draft is applied. */
    @FunctionalInterface
    public interface ActionSink {
        /**
         * Defines an action.
         *
         * @param action the action
         */
        void define(Action action);
    }

    /**
     * Assistance over a model store and an assistant.
     *
     * @param models    where models live
     * @param assistant the AI
     * @param handlers  the handler names actions may call
     * @param actions   where actions go when a draft is applied
     */
    public Assistance(ModelDesign models, ModelAssistant assistant, Set<String> handlers, ActionSink actions) {
        this.models = Objects.requireNonNull(models, "models");
        this.assistant = Objects.requireNonNull(assistant, "assistant");
        this.handlers = Set.copyOf(handlers);
        this.actions = Objects.requireNonNull(actions, "actions");
    }

    /**
     * Drafts models (and actions, lifecycles, taxonomies) from a description, and checks them.
     *
     * @param description the business in plain words
     * @return the draft and its problems
     */
    public Checked draft(String description) {
        Schema schema = models.schema();
        return check(assistant.draft(description, schema), schema);
    }

    /**
     * Asks for a change to a model, and checks it.
     *
     * @param modelId     the model's ID
     * @param instruction what to change
     * @return the draft and its problems
     */
    public Checked improve(String modelId, String instruction) {
        Schema schema = models.schema();
        Model model = models.getModel(modelId).orElseGet(() -> schema.requireModel(modelId));
        return check(assistant.improve(model, instruction, schema), schema);
    }

    /**
     * Explains a model in plain words.
     *
     * @param modelId the model's ID
     * @return the explanation
     */
    public String explain(String modelId) {
        Schema schema = models.schema();
        return assistant.explain(schema.requireModel(modelId), schema);
    }

    /**
     * Saves a checked draft: taxonomies and lifecycles first, then new models together and changed models one by
     * one, then actions.
     *
     * @param checked a draft with no problems
     * @throws IllegalArgumentException if it has problems
     */
    public void apply(Checked checked) {
        if (!checked.valid()) {
            throw new IllegalArgumentException("the draft has " + checked.problems().size() + " problem(s); fix them first");
        }
        Draft d = checked.draft();
        d.taxonomies().forEach(models::saveTaxonomy);
        d.lifecycles().forEach(models::saveLifecycle);
        List<Model> created = new ArrayList<>();
        for (Model m : d.models()) {
            if (models.getModel(m.id()).isPresent()) {
                models.updateModel(m);
            } else {
                created.add(m);
            }
        }
        if (!created.isEmpty()) {
            models.createModels(created);
        }
        d.actions().forEach(actions::define);
    }

    /** The schema with the draft in it, then each part of the draft checked against that. */
    private Checked check(Draft draft, Schema schema) {
        Map<String, Model> all = new LinkedHashMap<>();
        schema.declaredModels().forEach(m -> all.put(m.id(), m));
        draft.models().forEach(m -> all.put(m.id(), m));
        List<Taxonomy> taxonomies = new ArrayList<>(schema.taxonomies());
        taxonomies.removeIf(t -> draft.taxonomies().stream().anyMatch(n -> n.id().equals(t.id())));
        taxonomies.addAll(draft.taxonomies());
        List<Lifecycle> lifecycles = new ArrayList<>(schema.lifecycles());
        lifecycles.removeIf(l -> draft.lifecycles().stream().anyMatch(n -> n.id().equals(l.id())));
        lifecycles.addAll(draft.lifecycles());
        Schema next = Schema.builder().vocabulary(schema.vocabulary()).models(all.values()).taxonomies(taxonomies)
                .decisions(schema.decisions()).lifecycles(lifecycles).buildUnchecked();

        List<SchemaProblem> problems = new ArrayList<>();
        for (Taxonomy t : draft.taxonomies()) {
            problems.addAll(t.validate());
        }
        for (Lifecycle l : draft.lifecycles()) {
            problems.addAll(l.validate());
        }
        for (Model m : draft.models()) {
            for (SchemaProblem p : SchemaValidator.validate(m, next)) {
                problems.add(new SchemaProblem("models[" + m.id() + "]." + p.path(), p.message()));
            }
        }
        for (Action a : draft.actions()) {
            for (SchemaProblem p : ActionValidator.validate(a, next, handlers, Expressions.shared())) {
                problems.add(new SchemaProblem("actions[" + a.name() + "]." + p.path(), p.message()));
            }
        }
        return new Checked(draft, problems);
    }
}

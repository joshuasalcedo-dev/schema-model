package io.joshuasalcedo.schema.generator;

import java.util.List;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.port.in.Platform;

/**
 * What a {@link SchemaReader} found: models, actions, and what it could not carry over.
 *
 * @param models   the models, in the order found
 * @param actions  the actions (behaviour), in the order found
 * @param warnings what was left out or changed on the way, each naming where in the source
 */
public record Imported(List<Model> models, List<Action> actions, List<String> warnings) {

    /** Copies the lists. */
    public Imported {
        models = List.copyOf(models);
        actions = List.copyOf(actions);
        warnings = List.copyOf(warnings);
    }

    /**
     * The models as a schema, not checked: for writers, or to see the problems with {@link Schema#validate()}.
     *
     * @return the schema
     */
    public Schema schema() {
        return Schema.builder().models(models).buildUnchecked();
    }

    /**
     * Adds everything to a platform: the models together (they may point to each other), then the actions. All
     * models or none; each action is checked as it is defined.
     *
     * @param platform where it goes, e.g. an {@code Engine}
     */
    public void installInto(Platform platform) {
        platform.models().createModels(models);
        actions.forEach(platform::defineAction);
    }
}

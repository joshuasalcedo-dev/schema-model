package io.joshuasalcedo.schema.action;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.SchemaProblem;

/**
 * Checks a {@link Reaction} before it is defined: its name and event, that its expressions compile, and that the
 * models, fields and actions its effects name exist.
 */
public final class ReactionValidator {

    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,127}");
    private static final Pattern EVENT = Pattern.compile("[A-Za-z0-9_.-]{1,128}");

    private ReactionValidator() {
    }

    /**
     * Every problem with a reaction.
     *
     * @param reaction the reaction
     * @param schema   the models
     * @param actions  looks up actions by name
     * @return the problems; empty when it can be defined
     */
    public static List<SchemaProblem> validate(Reaction reaction, Schema schema,
                                               Function<String, java.util.Optional<Action>> actions) {
        List<SchemaProblem> problems = new ArrayList<>();
        if (!NAME.matcher(reaction.name()).matches()) {
            add(problems, "reaction.name", "must start with a letter and use letters, digits, _ . -");
        }
        if (!EVENT.matcher(reaction.on()).matches()) {
            add(problems, "reaction.on", "must be an event name such as customer.created");
        }
        expression(reaction.condition(), true, "reaction.condition", problems);
        if (reaction.effects().isEmpty()) {
            add(problems, "reaction.effects", "give at least one");
        }
        for (int i = 0; i < reaction.effects().size(); i++) {
            String at = "reaction.effects[" + i + "]";
            switch (reaction.effects().get(i)) {
                case Reaction.Effect.Create c -> {
                    Model m = entity(schema, c.model(), at + ".model", problems);
                    values(m, c.values(), at + ".values", problems);
                }
                case Reaction.Effect.Update u -> {
                    Model m = entity(schema, u.model(), at + ".model", problems);
                    expression(u.id(), false, at + ".id", problems);
                    if (u.id().isBlank()) {
                        add(problems, at + ".id", "is required");
                    }
                    values(m, u.changes(), at + ".changes", problems);
                }
                case Reaction.Effect.Delete d -> {
                    entity(schema, d.model(), at + ".model", problems);
                    expression(d.id(), false, at + ".id", problems);
                    if (d.id().isBlank()) {
                        add(problems, at + ".id", "is required");
                    }
                }
                case Reaction.Effect.Run r -> {
                    Action action = actions.apply(r.action()).orElse(null);
                    if (action == null) {
                        add(problems, at + ".action", "action '" + r.action() + "' was not found");
                    } else {
                        if (action.target() == Action.Target.EXISTING && r.id().isBlank()) {
                            add(problems, at + ".id", "action '" + r.action() + "' runs on a record; give its ID");
                        }
                        for (String name : r.input().keySet()) {
                            if (action.input().stream().noneMatch(f -> f.name().equals(name))) {
                                add(problems, at + ".input." + name, "is not an input of " + r.action());
                            }
                        }
                    }
                    expression(r.id(), false, at + ".id", problems);
                    r.input().forEach((k, v) -> expression(v, false, at + ".input." + k, problems));
                }
                case Reaction.Effect.Emit e -> {
                    if (!EVENT.matcher(e.event()).matches()) {
                        add(problems, at + ".event", "must be an event name such as order.shipped");
                    }
                }
            }
        }
        return problems;
    }

    private static Model entity(Schema schema, String id, String at, List<SchemaProblem> problems) {
        Model m = schema.model(id).orElse(null);
        if (m == null) {
            add(problems, at, "model '" + id + "' was not found");
        } else if (!m.isEntity()) {
            add(problems, at, "'" + id + "' is a value object; reactions change entities");
            return null;
        }
        return m;
    }

    private static void values(Model model, Map<String, String> values, String at, List<SchemaProblem> problems) {
        values.forEach((field, expr) -> {
            if (model != null && model.field(field).isEmpty()) {
                add(problems, at + "." + field, "is not a field of " + model.displayName());
            }
            expression(expr, false, at + "." + field, problems);
        });
    }

    private static void expression(String expression, boolean bool, String at, List<SchemaProblem> problems) {
        if (expression != null && !expression.isBlank()) {
            Expressions.shared().check(expression, bool).ifPresent(e -> add(problems, at, e));
        }
    }

    private static void add(List<SchemaProblem> problems, String path, String message) {
        problems.add(new SchemaProblem(path, path + " " + message));
    }
}

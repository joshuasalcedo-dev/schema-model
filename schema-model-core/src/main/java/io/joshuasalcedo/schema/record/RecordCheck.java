package io.joshuasalcedo.schema.record;

import java.util.List;
import io.joshuasalcedo.schema.SchemaProblem;

/**
 * What saving some values would say, without saving them: for a form to show every problem and warning as the user
 * types.
 *
 * @param problems what would refuse the save, each with a path
 * @param warnings what the save would report but allow (rules marked as warnings)
 */
public record RecordCheck(List<SchemaProblem> problems, List<SchemaProblem> warnings) {

    /** Copies the lists. */
    public RecordCheck {
        problems = List.copyOf(problems);
        warnings = List.copyOf(warnings);
    }

    /** @return true when the values could be saved */
    public boolean valid() {
        return problems.isEmpty();
    }
}

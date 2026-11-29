package io.joshuasalcedo.schema;

import java.util.Objects;

/**
 * A rule across a model's fields that every value must keep: {@code value.endDate >= value.startDate}.
 * <p>
 * It is CEL over {@code value} (the values), {@code today}, {@code now}, {@code phase} (the record's lifecycle phase,
 * e.g. {@code ACTIVE}, when the model has a state field) and {@code linked} (on an entity: the values of the
 * records its fields point to, by field name: {@code value.total <= linked.customer.creditLimit}).
 *
 * @param expression what must be true
 * @param message    what the caller is told when it is not; made from the expression when not given
 * @param when       CEL that must be true for the rule to apply, or empty for always: {@code phase == 'ACTIVE'}
 * @param severity   an ERROR refuses the values; a WARNING lets them be saved and reports the message
 */
public record Invariant(String expression, String message, String when, Severity severity) {

    /** How much a broken rule matters. */
    public enum Severity {
        /** The values are refused. */
        ERROR,
        /** The values are saved; the message is reported with the change. */
        WARNING
    }

    /** Fills in the message, an empty condition and ERROR. */
    public Invariant {
        expression = Objects.requireNonNullElse(expression, "");
        message = message == null || message.isBlank() ? "requires " + expression : message;
        when = Objects.requireNonNullElse(when, "");
        severity = Objects.requireNonNullElse(severity, Severity.ERROR);
    }

    /**
     * A rule that always applies and refuses values that break it: the form before conditions and severities
     * existed.
     *
     * @param expression what must be true
     * @param message    what the caller is told
     */
    public Invariant(String expression, String message) {
        this(expression, message, "", Severity.ERROR);
    }

    /**
     * A rule that refuses values that break it.
     *
     * @param expression what must be true
     * @param message    what the caller is told
     * @return the invariant
     */
    public static Invariant of(String expression, String message) {
        return new Invariant(expression, message);
    }

    /**
     * @param condition CEL that must be true for the rule to apply: {@code phase == 'ACTIVE'},
     *                  {@code value.kind == 'loan'}
     * @return this rule, applying only then
     */
    public Invariant when(String condition) {
        return new Invariant(expression, message, condition, severity);
    }

    /** @return this rule as a warning: the values are saved and the message is reported */
    public Invariant asWarning() {
        return new Invariant(expression, message, when, Severity.WARNING);
    }

    /** @return true for a warning */
    public boolean isWarning() {
        return severity == Severity.WARNING;
    }
}

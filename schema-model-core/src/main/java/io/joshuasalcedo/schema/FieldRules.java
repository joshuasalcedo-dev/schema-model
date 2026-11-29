package io.joshuasalcedo.schema;

import java.util.Objects;

/**
 * The business rules of one {@link Field} beyond its type and limits. Each expression is CEL over {@code value} (the
 * values being saved), {@code today}, {@code now} and, on a model with a state field, {@code phase} (its lifecycle
 * phase, e.g. {@code DONE}).
 *
 * @param requiredWhen CEL: when true, the field must have a value ({@code value.status == 'closed'}); empty for
 *                     never (beyond {@link Field#required()})
 * @param readOnlyWhen CEL over the record as it was: when true, the field cannot change ({@code phase == 'DONE'});
 *                     empty for never
 * @param unique       entities only: no two records of the model have the same value
 * @param immutable    once it has a value, it never changes (like an identity field, without being the ID)
 * @param defaultValue CEL giving the value when a new record has none ({@code today}, {@code 'draft'}, {@code 0});
 *                     empty for none
 * @param computed     CEL giving the value on every save, from the other fields
 *                     ({@code value.quantity * value.unitPrice}); the field cannot be given. Fields are computed in
 *                     field order, so one may use those above it. Empty when the field is not computed
 */
public record FieldRules(String requiredWhen, String readOnlyWhen, boolean unique, boolean immutable,
                         String defaultValue, String computed) {

    /** No rules. */
    public static final FieldRules NONE = new FieldRules("", "", false, false, "", "");

    /** Replaces null text with empty strings. */
    public FieldRules {
        requiredWhen = Objects.requireNonNullElse(requiredWhen, "");
        readOnlyWhen = Objects.requireNonNullElse(readOnlyWhen, "");
        defaultValue = Objects.requireNonNullElse(defaultValue, "");
        computed = Objects.requireNonNullElse(computed, "");
    }

    /** @return true when the value is computed */
    public boolean isComputed() {
        return !computed.isEmpty();
    }

    /** @return true when there are no rules */
    public boolean isEmpty() {
        return equals(NONE);
    }

    FieldRules withRequiredWhen(String v) {
        return new FieldRules(v, readOnlyWhen, unique, immutable, defaultValue, computed);
    }

    FieldRules withReadOnlyWhen(String v) {
        return new FieldRules(requiredWhen, v, unique, immutable, defaultValue, computed);
    }

    FieldRules withUnique() {
        return new FieldRules(requiredWhen, readOnlyWhen, true, immutable, defaultValue, computed);
    }

    FieldRules withImmutable() {
        return new FieldRules(requiredWhen, readOnlyWhen, unique, true, defaultValue, computed);
    }

    FieldRules withDefault(String v) {
        return new FieldRules(requiredWhen, readOnlyWhen, unique, immutable, v, computed);
    }

    FieldRules withComputed(String v) {
        return new FieldRules(requiredWhen, readOnlyWhen, unique, immutable, defaultValue, v);
    }
}

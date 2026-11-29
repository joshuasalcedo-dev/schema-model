package io.joshuasalcedo.schema;

/**
 * The type of a {@link Field}. Each type has one Java type in a stored record (see
 * {@link io.joshuasalcedo.schema.record.Record}).
 */
public enum FieldType {
    /** Free text, optionally matching the field's {@code pattern}; stored as {@code String}. */
    TEXT,
    /** A whole number; stored as {@code Long}. */
    INTEGER,
    /** An exact number such as an amount of money; stored as {@code BigDecimal}. */
    DECIMAL,
    /** True or false; stored as {@code Boolean}. */
    BOOLEAN,
    /** A calendar day; stored as {@code LocalDate}. */
    DATE,
    /** An instant in time; stored as {@code Instant}. */
    TIMESTAMP,
    /** One of the field's {@code choices}; stored as {@code String}. */
    CHOICE,
    /**
     * Another model (the field's {@code model}): a value object is embedded whole (stored as a {@code Map}), an
     * entity is referenced by its record ID (stored as {@code String}).
     */
    MODEL,
    /** A time of day without a date, such as an opening hour; stored as {@code LocalTime}. */
    TIME,
    /**
     * A length of time, such as a response time; stored as {@code Duration}. Written {@code PT4H30M} or
     * {@code 4h 30m}; expressions see it as a number of seconds.
     */
    DURATION,
    /**
     * Structured data the model does not describe (an integration's payload, settings); stored as maps, lists,
     * text, numbers and true/false, not checked further.
     */
    JSON,
    /** A UUID; stored lower-case as {@code String}. */
    UUID,
    /** A web address (http or https, with a host); stored as {@code String}. */
    URL,
    /** A phone number in international form (E.164, {@code +639171234567}); stored as {@code String}. */
    PHONE,
    /** An email address, its domain lower-cased; stored as {@code String}. */
    EMAIL
}

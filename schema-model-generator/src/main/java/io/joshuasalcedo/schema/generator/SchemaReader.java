package io.joshuasalcedo.schema.generator;

/**
 * Reads models and actions from another format. Implementations: {@link io.joshuasalcedo.schema.generator.openapi.OpenApiReader},
 * {@link io.joshuasalcedo.schema.generator.sql.SqlReader}.
 */
public interface SchemaReader {

    /** @return the format's name, e.g. {@code openapi} */
    String format();

    /**
     * Reads a source.
     *
     * @param source the whole text, e.g. an OpenAPI YAML document or a SQL script
     * @return the models and actions, with warnings for what could not be carried over
     * @throws IllegalArgumentException when the source cannot be read at all
     */
    Imported read(String source);
}

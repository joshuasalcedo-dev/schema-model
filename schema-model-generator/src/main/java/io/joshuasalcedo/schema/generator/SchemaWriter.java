package io.joshuasalcedo.schema.generator;

import java.util.List;
import java.util.Map;
import io.joshuasalcedo.schema.Schema;
import io.joshuasalcedo.schema.action.Action;

/**
 * Writes models and actions in another format. Implementations:
 * {@link io.joshuasalcedo.schema.generator.openapi.OpenApiWriter}, {@link io.joshuasalcedo.schema.generator.sql.SqlWriter},
 * {@link io.joshuasalcedo.schema.generator.java.JavaWriter},
 * {@link io.joshuasalcedo.schema.generator.jsonschema.JsonSchemaWriter}.
 */
public interface SchemaWriter {
    String FIELD_CODEC_EXTENSION = "x-field-codec";

    /** @return the format's name, e.g. {@code java} */
    String format();

    /**
     * Writes a schema.
     *
     * @param schema  the models (with what they inherit, through {@link Schema#model})
     * @param actions the actions; writers without a place for behaviour leave them out
     * @return the files: path relative to the output folder -> content
     */
    Map<String, String> write(Schema schema, List<Action> actions);
}

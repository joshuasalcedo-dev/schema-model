package io.joshuasalcedo.schema.schemaorg.template;

import java.util.List;
import io.joshuasalcedo.schema.FieldType;

/**
 * One property a schema.org type offers, as a template shows it before it becomes a field.
 *
 * @param name        its schema.org name, e.g. {@code worksFor}
 * @param description schema.org's description
 * @param javaType    the generated getter's type, e.g. {@code Organization.class} or {@code String.class}
 * @param fieldType   the schema-model field type it becomes
 * @param target      {@link FieldType#MODEL} only: the schema.org type it holds; null otherwise
 * @param choices     {@link FieldType#CHOICE} only: the enumeration's members; empty otherwise
 */
public record TemplateProperty(String name, String description, Class<?> javaType, FieldType fieldType,
                               Class<?> target, List<String> choices) {

    /** Copies the choices. */
    public TemplateProperty {
        choices = choices == null ? List.of() : List.copyOf(choices);
    }
}

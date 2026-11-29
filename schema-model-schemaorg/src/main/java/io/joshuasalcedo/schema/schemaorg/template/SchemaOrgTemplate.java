package io.joshuasalcedo.schema.schemaorg.template;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.FieldType;
import io.joshuasalcedo.schema.Ids;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.schemaorg.intangible.structuredvalue.StructuredValue;

/**
 * A schema.org type as a template for a schema-model {@link Model}: pick the properties you want and it makes the
 * model, with schema.org's names, descriptions and types.
 * <pre>{@code
 * Model customer = SchemaOrgTemplate.of(Person.class)
 *         .id("customer")
 *         .select("name", "email", "birthDate", "worksFor")
 *         .require("name", "email")
 *         .build();
 * }</pre>
 * Each property becomes a field of the matching type: text, URL, number, date, time, duration, true/false; an
 * enumeration a CHOICE of its members; another schema.org type a MODEL field pointing to that type's model ID
 * ({@code worksFor} points to {@code organization}), which you build from its own template or point elsewhere with
 * {@link #reference}. Types under StructuredValue (PostalAddress, GeoCoordinates, MonetaryAmount...) become value
 * objects, the rest entities. A template is a builder: not thread-safe, used once per model.
 */
public final class SchemaOrgTemplate {

    private final Class<?> type;
    private final SchemaOrgType info;
    private final Map<String, TemplateProperty> properties;
    private final Set<String> selected = new LinkedHashSet<>();
    private final Set<String> required = new LinkedHashSet<>();
    private final Set<String> repeated = new LinkedHashSet<>();
    private final Map<String, String> references = new HashMap<>();
    private String id;
    private String displayName;

    private SchemaOrgTemplate(Class<?> type) {
        this.type = type;
        this.info = type.getAnnotation(SchemaOrgType.class);
        if (info == null) {
            throw new IllegalArgumentException(type.getName() + " is not a schema.org type");
        }
        this.properties = read(type);
        this.displayName = info.name();
        this.id = Ids.fromDisplayName(info.name());
    }

    /**
     * The template of a generated schema.org interface.
     *
     * @param type e.g. {@code Person.class}
     * @return a new template with nothing selected
     * @throws IllegalArgumentException if it is not a schema.org type
     */
    public static SchemaOrgTemplate of(Class<?> type) {
        return new SchemaOrgTemplate(Objects.requireNonNull(type, "type"));
    }

    /**
     * The template of a schema.org type by its name.
     *
     * @param typeName schema.org's name, e.g. {@code LocalBusiness}
     * @return a new template with nothing selected
     * @throws IllegalArgumentException if schema.org has no such type
     */
    public static SchemaOrgTemplate of(String typeName) {
        Class<?> type = SchemaOrgTypes.ALL.get(typeName);
        if (type == null) {
            throw new IllegalArgumentException("schema.org has no type '" + typeName + "'");
        }
        return of(type);
    }

    /** @return the schema.org type's name, e.g. {@code Person} */
    public String typeName() {
        return info.name();
    }

    /** @return schema.org's description of the type */
    public String description() {
        return info.description();
    }

    /** @return every property the type offers, its own and inherited, by name */
    public List<TemplateProperty> properties() {
        return List.copyOf(properties.values());
    }

    /**
     * One property the type offers.
     *
     * @param name its schema.org name
     * @return the property
     * @throws IllegalArgumentException if the type has none by that name
     */
    public TemplateProperty property(String name) {
        TemplateProperty p = properties.get(name);
        if (p == null) {
            throw new IllegalArgumentException(info.name() + " has no property '" + name + "'");
        }
        return p;
    }

    /**
     * Sets the model's ID instead of the type's name in kebab case ({@code person}).
     *
     * @param id {@code [a-z0-9-]{3,63}}
     * @return this template
     */
    public SchemaOrgTemplate id(String id) {
        this.id = id;
        return this;
    }

    /**
     * Sets the model's display name instead of the type's name.
     *
     * @param displayName the name as written in code
     * @return this template
     */
    public SchemaOrgTemplate displayName(String displayName) {
        this.displayName = displayName;
        return this;
    }

    /**
     * Adds properties as fields, in the order given.
     *
     * @param names schema.org property names
     * @return this template
     * @throws IllegalArgumentException for a name the type does not have
     */
    public SchemaOrgTemplate select(String... names) {
        for (String name : names) {
            selected.add(property(name).name());
        }
        return this;
    }

    /**
     * Adds every property the type offers, by name.
     *
     * @return this template
     */
    public SchemaOrgTemplate selectAll() {
        selected.addAll(properties.keySet());
        return this;
    }

    /**
     * Makes fields required, selecting them if they are not yet.
     *
     * @param names schema.org property names
     * @return this template
     */
    public SchemaOrgTemplate require(String... names) {
        select(names);
        required.addAll(Arrays.asList(names));
        return this;
    }

    /**
     * Makes fields hold a list of values (schema.org allows several of every property), selecting them if they are
     * not yet.
     *
     * @param names schema.org property names
     * @return this template
     */
    public SchemaOrgTemplate repeated(String... names) {
        select(names);
        repeated.addAll(Arrays.asList(names));
        return this;
    }

    /**
     * Points a property that holds another type to a model of your own, instead of that type's default ID
     * ({@code worksFor} to {@code company} instead of {@code organization}). Selects it if it is not yet.
     *
     * @param name    a property that holds a schema.org type
     * @param modelId the model it points to
     * @return this template
     * @throws IllegalArgumentException if the property does not hold a type
     */
    public SchemaOrgTemplate reference(String name, String modelId) {
        if (property(name).fieldType() != FieldType.MODEL) {
            throw new IllegalArgumentException(info.name() + "." + name + " does not hold another type");
        }
        select(name);
        references.put(name, modelId);
        return this;
    }

    /**
     * Makes the model: the selected properties as fields, with schema.org's descriptions, and a link to the type's
     * page on schema.org.
     *
     * @return the model, not yet checked (a platform checks it when it is created)
     */
    public Model build() {
        Model.Builder model = StructuredValue.class.isAssignableFrom(type)
                ? Model.valueObject(displayName) : Model.entity(displayName);
        model.id(id).description(info.description()).relatedArticle("https://schema.org/" + info.name());
        for (String name : selected) {
            TemplateProperty p = properties.get(name);
            Field.Builder field = switch (p.fieldType()) {
                case CHOICE -> Field.choice(name, p.choices().toArray(String[]::new));
                case MODEL -> Field.model(name, references.getOrDefault(name, defaultId(p.target())));
                default -> Field.of(name, p.fieldType());
            };
            field.description(p.description());
            if (required.contains(name)) {
                field.required();
            }
            if (repeated.contains(name)) {
                field.repeated();
            }
            model.field(field.build());
        }
        return model.build();
    }

    /**
     * The model ID a template makes for a type by default, which MODEL fields pointing to it use.
     *
     * @param type a schema.org interface
     * @return its name in kebab case, e.g. {@code local-business}
     */
    public static String defaultId(Class<?> type) {
        SchemaOrgType t = type.getAnnotation(SchemaOrgType.class);
        return Ids.fromDisplayName(t == null ? type.getSimpleName() : t.name());
    }

    private static Map<String, TemplateProperty> read(Class<?> type) {
        List<TemplateProperty> found = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Method method : type.getMethods()) {
            SchemaOrgProperty p = method.getAnnotation(SchemaOrgProperty.class);
            if (p != null && seen.add(p.name())) {
                found.add(property(p, method.getReturnType()));
            }
        }
        found.sort(Comparator.comparing(p -> p.name().toLowerCase(java.util.Locale.ROOT)));
        Map<String, TemplateProperty> out = new LinkedHashMap<>();
        found.forEach(p -> out.put(p.name(), p));
        return out;
    }

    private static TemplateProperty property(SchemaOrgProperty p, Class<?> javaType) {
        SchemaOrgEnumeration e = javaType.getAnnotation(SchemaOrgEnumeration.class);
        if (e != null) {
            return e.values().length == 0
                    ? new TemplateProperty(p.name(), p.description(), javaType, FieldType.TEXT, null, List.of())
                    : new TemplateProperty(p.name(), p.description(), javaType, FieldType.CHOICE, null,
                                           List.of(e.values()));
        }
        if (javaType.isAnnotationPresent(SchemaOrgType.class)) {
            return new TemplateProperty(p.name(), p.description(), javaType, FieldType.MODEL, javaType, List.of());
        }
        FieldType t;
        if (javaType == URI.class) {
            t = FieldType.URL;
        } else if (javaType == Long.class) {
            t = FieldType.INTEGER;
        } else if (javaType == BigDecimal.class || javaType == Double.class) {
            t = FieldType.DECIMAL;
        } else if (javaType == Boolean.class) {
            t = FieldType.BOOLEAN;
        } else if (javaType == LocalDate.class) {
            t = FieldType.DATE;
        } else if (javaType == OffsetDateTime.class) {
            t = FieldType.TIMESTAMP;
        } else if (javaType == LocalTime.class) {
            t = FieldType.TIME;
        } else if (javaType == Duration.class) {
            t = FieldType.DURATION;
        } else {
            t = FieldType.TEXT;
        }
        return new TemplateProperty(p.name(), p.description(), javaType, t, null, List.of());
    }
}

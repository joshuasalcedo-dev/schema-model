package io.joshuasalcedo.schema.generator.schemaorg;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.FieldType;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.generator.Imported;
import io.joshuasalcedo.schema.schemaorg.template.SchemaOrgTemplate;
import io.joshuasalcedo.schema.schemaorg.template.SchemaOrgTypes;
import io.joshuasalcedo.schema.schemaorg.template.TemplateProperty;

/**
 * Uses schema.org as a reference for what was read: a model named like a schema.org type ({@code Person},
 * {@code Product}, {@code Order}) gets that type's description and a link to its page, and its fields named like the
 * type's properties get their descriptions. Nothing else changes; where schema.org would type a field differently
 * ({@code email} read as plain text, schema.org's an email address) a hint says so.
 * <pre>{@code
 * Imported read = SchemaOrgHints.apply(new SqlReader().read(sql));
 * read.warnings();   // ... "customer.email: schema.org's Person.email ... consider EMAIL"
 * }</pre>
 */
public final class SchemaOrgHints {

    private SchemaOrgHints() {
    }

    /**
     * Fills in descriptions and links from schema.org, and adds hints to the warnings.
     *
     * @param imported what a reader found
     * @return the same with schema.org's descriptions where its own were empty
     */
    public static Imported apply(Imported imported) {
        List<String> warnings = new ArrayList<>(imported.warnings());
        List<Model> models = new ArrayList<>();
        for (Model model : imported.models()) {
            models.add(template(model).map(t -> enrich(model, t, warnings)).orElse(model));
        }
        return new Imported(models, imported.actions(), warnings);
    }

    /**
     * The schema.org type a model is named after, if any: its display name as is, or in the singular.
     *
     * @param model a model
     * @return the type's template
     */
    public static Optional<SchemaOrgTemplate> template(Model model) {
        String name = model.displayName().replaceAll("\\s+", "");
        for (String candidate : List.of(name, name.replaceAll("s$", ""))) {
            if (SchemaOrgTypes.ALL.containsKey(candidate)) {
                return Optional.of(SchemaOrgTemplate.of(candidate));
            }
        }
        return Optional.empty();
    }

    private static Model enrich(Model model, SchemaOrgTemplate t, List<String> warnings) {
        Map<String, TemplateProperty> props = t.properties().stream()
                .collect(Collectors.toMap(TemplateProperty::name, Function.identity()));
        List<Field> fields = new ArrayList<>();
        for (Field f : model.fields()) {
            TemplateProperty p = props.get(f.name());
            if (p == null) {
                fields.add(f);
                continue;
            }
            if (p.fieldType() != f.type() && p.fieldType() != FieldType.MODEL && f.type() != FieldType.MODEL) {
                warnings.add(model.id() + "." + f.name() + ": schema.org's " + t.typeName() + "." + p.name()
                             + " is " + p.fieldType() + "; this is " + f.type());
            }
            fields.add(f.description().isEmpty() ? f.toBuilder().description(p.description()).build() : f);
        }
        Model.Builder b = model.toBuilder().fields(fields);
        if (model.description().isEmpty()) {
            b.description(t.description());
        }
        String link = "https://schema.org/" + t.typeName();
        if (!model.relatedArticles().contains(link)) {
            b.relatedArticle(link);
        }
        return b.build();
    }
}

package io.joshuasalcedo.schema.schemaorg.template;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a generated getter as a schema.org property. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface SchemaOrgProperty {

    /** @return the property's name on schema.org, e.g. {@code worksFor} */
    String name();

    /** @return schema.org's description of it */
    String description() default "";
}

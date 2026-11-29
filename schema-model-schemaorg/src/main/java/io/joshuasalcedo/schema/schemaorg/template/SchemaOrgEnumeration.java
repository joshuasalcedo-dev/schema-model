package io.joshuasalcedo.schema.schemaorg.template;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a generated enum (or enumeration interface) as a schema.org enumeration. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SchemaOrgEnumeration {

    /** @return the enumeration's name on schema.org, e.g. {@code ItemAvailability} */
    String name();

    /** @return schema.org's description of it */
    String description() default "";

    /** @return the names of its members, and of its sub-enumerations' members, as schema.org writes them */
    String[] values() default {};
}

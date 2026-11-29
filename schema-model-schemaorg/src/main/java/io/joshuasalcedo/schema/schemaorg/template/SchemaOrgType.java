package io.joshuasalcedo.schema.schemaorg.template;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a generated interface as a schema.org type. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SchemaOrgType {

    /** @return the type's name on schema.org, e.g. {@code LocalBusiness} */
    String name();

    /** @return schema.org's description of it */
    String description() default "";
}

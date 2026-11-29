package io.joshuasalcedo.schema.schemaorg;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.FieldType;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.engine.Engine;
import io.joshuasalcedo.schema.record.Record;
import io.joshuasalcedo.schema.schemaorg.intangible.Offer;
import io.joshuasalcedo.schema.schemaorg.intangible.enumeration.ItemAvailability;
import io.joshuasalcedo.schema.schemaorg.intangible.structuredvalue.PostalAddress;
import io.joshuasalcedo.schema.schemaorg.intangible.structuredvalue.impl.PostalAddressImpl;
import io.joshuasalcedo.schema.schemaorg.organization.LocalBusiness;
import io.joshuasalcedo.schema.schemaorg.organization.Organization;
import io.joshuasalcedo.schema.schemaorg.organization.impl.LocalBusinessImpl;
import io.joshuasalcedo.schema.schemaorg.person.Person;
import io.joshuasalcedo.schema.schemaorg.person.impl.PersonImpl;
import io.joshuasalcedo.schema.schemaorg.place.Place;
import io.joshuasalcedo.schema.schemaorg.template.SchemaOrgTemplate;
import io.joshuasalcedo.schema.schemaorg.template.SchemaOrgTypes;

/** The generated Java types, and building schema-model models from them as templates. */
class SchemaOrgTest {

    @Test
    void typesInheritAsSchemaOrgDoesAndReferencesAreTyped() {
        LocalBusiness diner = new LocalBusinessImpl();
        diner.setName("Corner Diner");
        PostalAddress address = new PostalAddressImpl();
        address.setStreetAddress("1 Main St");
        diner.setAddress(address);
        assertThat(diner).isInstanceOf(Organization.class).isInstanceOf(Place.class);

        Person ana = new PersonImpl();
        ana.setName("Ana");
        ana.setWorksFor(diner);                 // a LocalBusiness is an Organization
        ana.setBirthDate(LocalDate.of(1990, 5, 1));
        assertThat(ana.getWorksFor().getName()).isEqualTo("Corner Diner");
        assertThat(((Place) ana.getWorksFor()).getAddress()).isSameAs(address);
    }

    @Test
    void enumerationsAreJavaEnums() {
        assertThat(ItemAvailability.valueOf("InStock")).isNotNull();
        assertThat(SchemaOrgTypes.ALL).containsKey("LocalBusiness").hasSizeGreaterThan(700);
    }

    @Test
    void aTemplateMakesAModelFromTheChosenFields() {
        Model customer = SchemaOrgTemplate.of(Person.class)
                .id("customer")
                .select("name", "email", "birthDate", "worksFor")
                .require("name")
                .build();
        assertThat(customer.id()).isEqualTo("customer");
        assertThat(customer.isEntity()).isTrue();
        assertThat(customer.fields()).extracting(Field::name).containsExactly("name", "email", "birthDate", "worksFor");
        assertThat(customer.field("birthDate").orElseThrow().type()).isEqualTo(FieldType.DATE);
        assertThat(customer.field("worksFor").orElseThrow().model()).isEqualTo("organization");
        assertThat(customer.field("name").orElseThrow().required()).isTrue();
        assertThat(customer.field("name").orElseThrow().description()).isNotBlank();
        assertThat(customer.relatedArticles()).containsExactly("https://schema.org/Person");
    }

    @Test
    void enumerationsBecomeChoicesAndStructuredValuesValueObjects() {
        Model offer = SchemaOrgTemplate.of(Offer.class).select("price", "availability").build();
        assertThat(offer.field("availability").orElseThrow().choices()).contains("InStock", "OutOfStock");
        assertThat(offer.field("price").orElseThrow().type()).isEqualTo(FieldType.TEXT); // Number or Text
        assertThat(SchemaOrgTemplate.of("PostalAddress").build().isValueObject()).isTrue();
    }

    @Test
    void aTemplateOffersInheritedPropertiesAndRefusesUnknownOnes() {
        SchemaOrgTemplate shop = SchemaOrgTemplate.of("LocalBusiness");
        assertThat(shop.properties()).extracting(p -> p.name())
                .contains("name", "founder", "geo", "openingHours", "currenciesAccepted");
        assertThatThrownBy(() -> shop.select("wings")).hasMessageContaining("LocalBusiness has no property 'wings'");
        assertThatThrownBy(() -> SchemaOrgTemplate.of("Unicorn")).hasMessageContaining("no type 'Unicorn'");
    }

    @Test
    void templatesMakeAWorkingSchema() {
        Engine engine = Engine.builder().build();
        engine.models().createModels(List.of(
                SchemaOrgTemplate.of("PostalAddress").select("streetAddress", "addressLocality").build(),
                SchemaOrgTemplate.of("LocalBusiness").id("shop")
                        .select("name", "address", "openingHours").require("name").build(),
                SchemaOrgTemplate.of("Person").select("name", "email").reference("worksFor", "shop").build()));
        Record shop = engine.create("shop", Map.of("name", "Corner Diner",
                                                   "address", Map.of("streetAddress", "1 Main St")));
        Record ana = engine.create("person", Map.of("name", "Ana", "email", "ana@example.com",
                                                    "worksFor", shop.id()));
        assertThat(ana.values()).containsEntry("worksFor", shop.id());
    }
}

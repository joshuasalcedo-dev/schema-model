package io.joshuasalcedo.schema.generator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import io.joshuasalcedo.schema.FieldType;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.SchemaException;
import io.joshuasalcedo.schema.action.Action;
import io.joshuasalcedo.schema.engine.Engine;
import io.joshuasalcedo.schema.generator.openapi.OpenApiReader;
import io.joshuasalcedo.schema.generator.openapi.OpenApiWriter;
import io.joshuasalcedo.schema.record.Record;

class OpenApiTest {

    static final String API = """
            openapi: 3.0.3
            info: {title: Pets, version: 1.0.0}
            paths:
              /pets/{id}/adopt:
                post:
                  operationId: AdoptPet
                  summary: Gives a pet a home
                  parameters: [{name: id, in: path, required: true, schema: {type: string}}]
                  x-rules:
                    - {expression: "record.status == 'available'", message: only available pets can be adopted}
                  x-steps:
                    - {set: status, to: "'adopted'"}
                    - {set: owner, to: input.owner}
                    - {emit: pet.adopted}
                  requestBody:
                    content:
                      application/json:
                        schema:
                          type: object
                          required: [owner]
                          properties:
                            owner: {type: string, minLength: 2}
                  responses: {'200': {description: OK}}
              /pets:
                get:
                  responses: {'200': {description: OK}}
            components:
              schemas:
                Animal:
                  type: object
                  properties:
                    id: {type: string}
                    name: {type: string, maxLength: 50}
                  required: [name]
                Pet:
                  description: An animal looking for a home
                  allOf:
                    - $ref: '#/components/schemas/Animal'
                    - type: object
                      properties:
                        status: {type: string, enum: [available, adopted]}
                        owner: {type: string}
                        born: {type: string, format: date}
                        weight: {type: number, minimum: 0}
                        tags: {type: array, items: {type: string}}
                        address: {$ref: '#/components/schemas/Address'}
                Address:
                  type: object
                  properties:
                    street: {type: string}
                    email: {type: string, format: email}
            """;

    @Test
    void schemasBecomeModelsWithInheritance() {
        Imported read = new OpenApiReader().read(API);
        assertThat(read.models()).extracting(Model::id).containsExactly("animal", "pet", "address");
        Model pet = read.models().get(1);
        assertThat(pet.isEntity()).isTrue();                     // inherits Animal's id
        assertThat(pet.parents()).containsExactly("animal");
        assertThat(pet.description()).isEqualTo("An animal looking for a home");
        assertThat(pet.field("status").orElseThrow().choices()).containsExactly("available", "adopted");
        assertThat(pet.field("born").orElseThrow().type()).isEqualTo(FieldType.DATE);
        assertThat(pet.field("tags").orElseThrow().repeated()).isTrue();
        assertThat(pet.field("address").orElseThrow().model()).isEqualTo("address");
        assertThat(read.models().get(2).isValueObject()).isTrue();
        assertThat(read.models().get(2).field("email").orElseThrow().type()).isEqualTo(FieldType.EMAIL);
        assertThat(read.schema().validate()).isEmpty();
    }

    @Test
    void aCommandPathBecomesAnActionWithItsBehaviour() {
        Imported read = new OpenApiReader().read(API);
        assertThat(read.actions()).hasSize(1);
        Action adopt = read.actions().getFirst();
        assertThat(adopt.name()).isEqualTo("AdoptPet");
        assertThat(adopt.model()).isEqualTo("pet");
        assertThat(adopt.input()).extracting(f -> f.name()).containsExactly("owner");
        assertThat(adopt.rules()).hasSize(1);
        assertThat(adopt.steps()).hasSize(3);

        Engine engine = Engine.builder().build();
        read.installInto(engine);
        engine.create("pet", Map.of("id", "p-1", "name", "Rex", "status", "available"));
        Record adopted = engine.run("AdoptPet", "p-1", Map.of("owner", "Ana"));
        assertThat(adopted.values()).containsEntry("status", "adopted").containsEntry("owner", "Ana");
        assertThatThrownBy(() -> engine.run("AdoptPet", "p-1", Map.of("owner", "Ben")))
                .isInstanceOf(SchemaException.class).hasMessageContaining("only available pets");
    }

    @Test
    void writingAndReadingBackKeepsModelsAndBehaviour() {
        Imported read = new OpenApiReader().read(API);
        String yaml = new OpenApiWriter().write(read.schema(), read.actions()).get("openapi.yaml");
        assertThat(yaml).contains("/pets/{id}/adopt-pet", "x-rules", "x-steps", "allOf");
        Imported again = new OpenApiReader().read(yaml);
        assertThat(again.models()).extracting(Model::id).containsExactlyInAnyOrder("animal", "pet", "address");
        Model pet = again.models().stream().filter(m -> m.id().equals("pet")).findFirst().orElseThrow();
        assertThat(pet.parents()).containsExactly("animal");
        assertThat(pet.field("weight").orElseThrow().min()).isEqualByComparingTo("0");
        assertThat(again.actions()).extracting(Action::name).containsExactly("AdoptPet");
        assertThat(again.actions().getFirst().steps()).isEqualTo(read.actions().getFirst().steps());
        assertThat(again.schema().validate()).isEmpty();
    }
}

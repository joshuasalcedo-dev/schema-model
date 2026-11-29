package io.joshuasalcedo.schema.generator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import io.joshuasalcedo.schema.Field;
import io.joshuasalcedo.schema.FieldType;
import io.joshuasalcedo.schema.Model;
import io.joshuasalcedo.schema.SchemaException;
import io.joshuasalcedo.schema.engine.Engine;
import io.joshuasalcedo.schema.generator.sql.SqlReader;
import io.joshuasalcedo.schema.generator.sql.SqlWriter;

class SqlTest {

    static final String DDL = """
            CREATE TYPE order_status AS ENUM ('open', 'paid', 'cancelled');

            CREATE TABLE customers (
                id varchar(36) PRIMARY KEY,
                email varchar(120) NOT NULL,
                tier text CHECK (tier IN ('basic', 'gold')),
                created_at timestamptz NOT NULL
            );

            CREATE TABLE orders (
                number text NOT NULL,
                customer_id varchar(36) NOT NULL REFERENCES customers (id),
                status order_status NOT NULL,
                total numeric(12, 2) NOT NULL,
                tags text[],
                start_date date,
                end_date date,
                PRIMARY KEY (number),
                CHECK (end_date >= start_date)
            );

            CREATE INDEX orders_customer ON orders (customer_id);
            """;

    @Test
    void tablesBecomeEntities() {
        Imported read = new SqlReader().read(DDL);
        assertThat(read.models()).extracting(Model::id).containsExactly("customer", "order");
        Model order = read.models().get(1);
        assertThat(order.field("number").orElseThrow().identity()).isTrue();
        Field customer = order.field("customer").orElseThrow();
        assertThat(customer.type()).isEqualTo(FieldType.MODEL);
        assertThat(customer.model()).isEqualTo("customer");
        assertThat(customer.required()).isTrue();
        assertThat(order.field("status").orElseThrow().choices()).containsExactly("open", "paid", "cancelled");
        assertThat(order.field("total").orElseThrow().scale()).isEqualTo(2);
        assertThat(order.field("tags").orElseThrow().repeated()).isTrue();
        assertThat(order.invariants()).extracting(i -> i.expression()).containsExactly("!has(value.endDate) || !has(value.startDate) || (value.endDate >= value.startDate)");
        Model customerModel = read.models().getFirst();
        assertThat(customerModel.field("tier").orElseThrow().choices()).containsExactly("basic", "gold");
        assertThat(customerModel.field("email").orElseThrow().maxLength()).isEqualTo(120);
        assertThat(customerModel.field("createdAt").orElseThrow().type()).isEqualTo(FieldType.TIMESTAMP);
        assertThat(read.schema().validate()).isEmpty();
    }

    @Test
    void theModelsWorkInAnEngineWithTheCheckAsAnInvariant() {
        Engine engine = Engine.builder().build();
        new SqlReader().read(DDL).installInto(engine);
        engine.create("customer", Map.of("id", "c-1", "email", "a@example.com", "createdAt", "2026-01-01T00:00:00Z"));
        engine.create("order", Map.of("number", "o-1", "customer", "c-1", "status", "open", "total", "10.5"));
        assertThatThrownBy(() -> engine.create("order", Map.of(
                "number", "o-2", "customer", "c-1", "status", "open", "total", "1",
                "startDate", "2026-02-01", "endDate", "2026-01-01")))
                .isInstanceOf(SchemaException.class).hasMessageContaining("end_date >= start_date");
    }

    @Test
    void writingAndReadingBackGivesTheSameModels() {
        Imported read = new SqlReader().read(DDL);
        String sql = new SqlWriter().write(read.schema(), List.of()).get("schema.sql");
        assertThat(sql).contains("CREATE TABLE orders", "customer_id text NOT NULL",
                                 "ALTER TABLE orders ADD FOREIGN KEY (customer_id) REFERENCES customers (id)",
                                 "status text NOT NULL CHECK (status IN ('open', 'paid', 'cancelled'))");
        Imported again = new SqlReader().read(sql);
        assertThat(again.models()).extracting(Model::id).containsExactly("customer", "order");
        Model order = again.models().get(1);
        assertThat(order.field("customer").orElseThrow().model()).isEqualTo("customer");
        assertThat(order.field("status").orElseThrow().choices()).containsExactly("open", "paid", "cancelled");
        assertThat(order.field("total").orElseThrow().scale()).isEqualTo(2);
    }
}

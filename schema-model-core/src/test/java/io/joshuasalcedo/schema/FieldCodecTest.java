package io.joshuasalcedo.schema;

import io.joshuasalcedo.schema.engine.Engine;
import io.joshuasalcedo.schema.record.FieldCodec;
import io.joshuasalcedo.schema.record.FieldCodecs;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FieldCodecTest {
    record ExactAmount(BigDecimal value) {}
    record Label(String text) {}

    @Test
    void usesTheCodecSelectedByEachField() {
        var codecs = new FieldCodecs(
                new FieldCodec.Mapping<>("exact", ExactAmount.class,
                        raw -> new ExactAmount(new BigDecimal(raw.toString())), ExactAmount::value),
                new FieldCodec.Mapping<>("label", Label.class, raw -> new Label(raw.toString()), Label::text));
        var engine = engine(codecs);
        var amount = new BigDecimal("9007199254740993.27");
        var record = engine.create("entry", Map.of("id", "a", "amount", amount.toPlainString(),
                "label", "first", "builtIn", "1.23"));
        assertEquals(new ExactAmount(amount), record.values().get("amount"));
        assertEquals(new Label("first"), record.values().get("label"));
        assertEquals(new BigDecimal("1.23"), record.values().get("builtIn"));
        assertEquals(Map.of("id", "a", "amount", amount, "label", "first", "builtIn", new BigDecimal("1.23")),
                codecs.toWireValue(record.values()));
    }

    @Test
    void reportsUnregisteredCodecsAsFieldProblems() {
        var failure = assertThrows(SchemaException.class,
                () -> engine(FieldCodecs.NONE).create("entry", Map.of("id", "a", "amount", "10.00")));
        assertTrue(failure.getMessage().contains("record.amount"));
        assertTrue(failure.getMessage().contains("exact"));
    }

    private Engine engine(FieldCodecs codecs) {
        var engine = Engine.builder().fieldCodecs(codecs).build();
        engine.models().createModel(Model.entity("Entry").field(Field.text("id").identity().required())
                .field(Field.typed("amount", "exact").required()).field(Field.typed("label", "label"))
                .field(Field.decimal("builtIn")).build());
        return engine;
    }
}

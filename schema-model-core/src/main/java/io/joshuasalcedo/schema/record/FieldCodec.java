package io.joshuasalcedo.schema.record;

import java.util.Objects;
import java.util.function.Function;

/**
 * Converts one opt-in JSON-backed field into a typed Java value and projects it to a wire value.
 * @param <T> the value type
 */
public sealed interface FieldCodec<T> permits FieldCodec.Mapping {
    String id();

    Class<T> valueType();

    T decode(Object raw);

    Object encode(T value);

    /**
     * Defines a codec from functions supplied by the host library. Decoding failures are signaled with
     * IllegalArgumentException. Wire values must consist of JSON-compatible values.
     */
    record Mapping<T>(String id, Class<T> valueType, Function<Object, T> decoder, Function<T, Object> encoder)
            implements FieldCodec<T> {
        public Mapping {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("Codec ID is required");
            }
            Objects.requireNonNull(valueType);
            Objects.requireNonNull(decoder);
            Objects.requireNonNull(encoder);
        }

        @Override
        public T decode(Object raw) {
            return valueType.isInstance(raw) ? valueType.cast(raw)
                    : valueType.cast(Objects.requireNonNull(decoder.apply(raw), "Decoder returned null"));
        }

        @Override
        public Object encode(T value) {
            return encoder.apply(value);
        }
    }
}

package io.joshuasalcedo.schema.record;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Immutable registrations used by conversion and schema generation. */
public final class FieldCodecs {
    public static final FieldCodecs NONE = new FieldCodecs();
    private final Map<String, FieldCodec<?>> byId;
    private final Map<Class<?>, FieldCodec<?>> byType;

    public FieldCodecs(FieldCodec<?>... codecs) {
        var ids = new HashMap<String, FieldCodec<?>>();
        var types = new HashMap<Class<?>, FieldCodec<?>>();
        for (var codec : codecs) {
            if (ids.putIfAbsent(codec.id(), codec) != null || types.putIfAbsent(codec.valueType(), codec) != null) {
                throw new IllegalArgumentException("Duplicate field codec ID or Java type: " + codec.id());
            }
        }
        byId = Map.copyOf(ids);
        byType = Map.copyOf(types);
    }

    public Optional<FieldCodec<?>> find(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    public FieldCodec<?> require(String id) {
        return find(id).orElseThrow(() -> new IllegalArgumentException("Unknown field codec: " + id));
    }

    /** Projects registered values in a record for output without applying CEL numeric conversions. */
    public Object toWireValue(Object value) {
        return switch (value) {
            case null -> null;
            case Map<?, ?> map -> {
                var wire = new LinkedHashMap<String, Object>();
                map.forEach((key, item) -> wire.put(String.valueOf(key), toWireValue(item)));
                yield wire;
            }
            case Collection<?> collection -> collection.stream().map(this::toWireValue).toList();
            default -> project(value);
        };
    }

    Object project(Object value) {
        var codec = byType.get(value.getClass());
        return codec == null ? value : encode(codec, value);
    }

    private static <T> Object encode(FieldCodec<T> codec, Object value) {
        return codec.encode(codec.valueType().cast(value));
    }
}

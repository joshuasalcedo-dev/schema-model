package io.joshuasalcedo.schema.record;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How values of the TIME, DURATION, JSON, UUID, URL, PHONE and EMAIL field types are read and cleaned up: the one
 * place records, rule templates and queries share, so a value means the same everywhere.
 */
public final class TypedValues {

    private static final Pattern UUID_TEXT = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern E164 = Pattern.compile("\\+[1-9][0-9]{6,14}");
    private static final Pattern PHONE_SEPARATORS = Pattern.compile("[\\s().\\-]");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s.]+");
    private static final Pattern SHORT_DURATION = Pattern.compile(
            "(?:(\\d+)\\s*d)?\\s*(?:(\\d+)\\s*h)?\\s*(?:(\\d+)\\s*m)?\\s*(?:(\\d+)\\s*s)?", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");

    private TypedValues() {
    }

    /**
     * A time of day: a {@link LocalTime}, or text such as {@code 08:30} or {@code 08:30:15}.
     *
     * @param raw the value
     * @return the time
     * @throws IllegalArgumentException when it is not one
     */
    public static LocalTime time(Object raw) {
        if (raw instanceof LocalTime t) {
            return t;
        }
        try {
            return LocalTime.parse(String.valueOf(raw).strip());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("must be a time of day like 08:30");
        }
    }

    /**
     * A length of time: a {@link Duration}, ISO-8601 text ({@code PT4H30M}, {@code P2D}) or the short form
     * ({@code 4h 30m}, {@code 2d}, {@code 90s}).
     *
     * @param raw the value
     * @return the duration
     * @throws IllegalArgumentException when it is not one
     */
    public static Duration duration(Object raw) {
        if (raw instanceof Duration d) {
            return d;
        }
        String text = String.valueOf(raw).strip();
        if (text.toUpperCase(Locale.ROOT).startsWith("P") || text.startsWith("-P")) {
            try {
                return Duration.parse(text.toUpperCase(Locale.ROOT));
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("'" + text + "' is not a duration like PT4H30M or 4h 30m");
            }
        }
        Matcher m = SHORT_DURATION.matcher(text);
        if (text.isEmpty() || !m.matches()) {
            throw new IllegalArgumentException("must be a duration like PT4H30M or 4h 30m");
        }
        Duration d = Duration.ZERO;
        long[] unit = {86_400, 3_600, 60, 1};
        for (int i = 0; i < 4; i++) {
            if (m.group(i + 1) != null) {
                d = d.plusSeconds(Long.parseLong(m.group(i + 1)) * unit[i]);
            }
        }
        return d;
    }

    /**
     * A UUID, lower-case: {@code 0f8fad5b-d9cb-469f-a165-70867728950e}.
     *
     * @param raw the value
     * @return the UUID as text
     * @throws IllegalArgumentException when it is not one
     */
    public static String uuid(Object raw) {
        String text = String.valueOf(raw).strip();
        if (!UUID_TEXT.matcher(text).matches()) {
            throw new IllegalArgumentException("must be a UUID like 0f8fad5b-d9cb-469f-a165-70867728950e");
        }
        return text.toLowerCase(Locale.ROOT);
    }

    /**
     * A web address: absolute, {@code http} or {@code https}, with a host. The scheme and host are lower-cased.
     *
     * @param raw the value
     * @return the address
     * @throws IllegalArgumentException when it is not one
     */
    public static String url(Object raw) {
        String text = String.valueOf(raw).strip();
        try {
            URI uri = new URI(text);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!(scheme.equals("http") || scheme.equals("https")) || uri.getHost() == null) {
                throw new IllegalArgumentException("must be a web address like https://example.com/page");
            }
            return new URI(scheme, uri.getUserInfo(), uri.getHost().toLowerCase(Locale.ROOT), uri.getPort(),
                           uri.getPath(), uri.getQuery(), uri.getFragment()).toString();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("must be a web address like https://example.com/page");
        }
    }

    /**
     * A phone number in international form (E.164): {@code +639171234567}. Spaces, dashes, dots and brackets are
     * removed first, and a leading {@code 00} becomes {@code +}.
     *
     * @param raw the value
     * @return the number
     * @throws IllegalArgumentException when it is not one
     */
    public static String phone(Object raw) {
        String text = PHONE_SEPARATORS.matcher(String.valueOf(raw).strip()).replaceAll("");
        if (text.startsWith("00")) {
            text = "+" + text.substring(2);
        }
        if (!E164.matcher(text).matches()) {
            throw new IllegalArgumentException("must be an international phone number like +63 917 123 4567");
        }
        return text;
    }

    /**
     * An email address, with the domain lower-cased: {@code Ana@Example.COM} becomes {@code Ana@example.com}.
     *
     * @param raw the value
     * @return the address
     * @throws IllegalArgumentException when it is not one
     */
    public static String email(Object raw) {
        String text = String.valueOf(raw).strip();
        if (!EMAIL.matcher(text).matches()) {
            throw new IllegalArgumentException("must be an email address like ana@example.com");
        }
        int at = text.lastIndexOf('@');
        return text.substring(0, at + 1) + text.substring(at + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * Structured data as JSON holds it: maps with text keys, lists, text, numbers, true/false and null. Whole numbers
     * become {@code Long}, other numbers {@code BigDecimal}; maps and lists are copied.
     *
     * @param raw the value
     * @return the copy
     * @throws IllegalArgumentException when something in it is not JSON-like
     */
    public static Object json(Object raw) {
        return switch (raw) {
            case null -> null;
            case String s -> s;
            case Boolean b -> b;
            case Long l -> l;
            case Integer i -> i.longValue();
            case Short s -> s.longValue();
            case Byte b -> b.longValue();
            case BigInteger b -> new BigDecimal(b);
            case BigDecimal d -> d;
            case Double d -> BigDecimal.valueOf(d);
            case Float f -> new BigDecimal(f.toString());
            case Map<?, ?> m -> {
                Map<String, Object> out = new LinkedHashMap<>();
                m.forEach((k, v) -> out.put(String.valueOf(k), json(v)));
                yield out;
            }
            case Iterable<?> items -> {
                List<Object> out = new ArrayList<>();
                items.forEach(v -> out.add(json(v)));
                yield out;
            }
            default -> throw new IllegalArgumentException("must be JSON data (maps, lists, text, numbers, true/false); "
                                                          + "got " + raw.getClass().getSimpleName());
        };
    }

    /**
     * A time of day as expressions see it: fixed-width {@code HH:mm:ss}, which compares correctly as text.
     *
     * @param time the time
     * @return the text
     */
    public static String clock(LocalTime time) {
        return CLOCK.format(time);
    }

    /**
     * A duration the way people read it: {@code 1d 4h 30m}, {@code 45s}, {@code 0s}.
     *
     * @param d the duration
     * @return the text
     */
    public static String readable(Duration d) {
        if (d.isZero()) {
            return "0s";
        }
        StringBuilder out = new StringBuilder(d.isNegative() ? "-" : "");
        Duration a = d.abs();
        long[] parts = {a.toDaysPart(), a.toHoursPart(), a.toMinutesPart(), a.toSecondsPart()};
        String[] units = {"d", "h", "m", "s"};
        for (int i = 0; i < 4; i++) {
            if (parts[i] != 0) {
                out.append(out.isEmpty() || out.toString().equals("-") ? "" : " ").append(parts[i]).append(units[i]);
            }
        }
        return out.toString();
    }
}

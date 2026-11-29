package io.joshuasalcedo.schema.record;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Which records of a model to read: filters that must all hold, the order, and one page of the result.
 * <pre>{@code
 * RecordQuery.of("facility")
 *         .where("status", Op.IN, List.of("active", "under_maintenance"))
 *         .where("name", Op.CONTAINS, "north")
 *         .where("capacity", Op.GTE, 100)
 *         .sortBy("name")
 *         .page(0, 25)
 *         .build();
 * }</pre>
 * {@link io.joshuasalcedo.schema.port.in.Platform#query} checks a query against its model and turns each value into
 * the field's type (a date string becomes a date, a number a decimal) before it reaches the
 * {@link io.joshuasalcedo.schema.port.out.RecordRepository}, so an adapter can translate it directly: in SQL, one
 * {@code WHERE} condition per filter, {@code ORDER BY} the sort, then {@code OFFSET}/{@code LIMIT}.
 * <p>
 * The meaning every adapter keeps, as {@link #matches} and {@link #comparator} implement it in memory:
 * <ul>
 *     <li>On a repeated field, a filter holds when any of its values matches.</li>
 *     <li>A record without a value for the field matches only {@link Op#NE} and {@link Op#ABSENT}.</li>
 *     <li>{@link Op#CONTAINS} and {@link Op#STARTS_WITH} compare text ignoring case.</li>
 *     <li>Records without a value sort last; records that sort equal keep their ID order.</li>
 * </ul>
 *
 * @param model   the entity model's ID
 * @param filters conditions that must all hold; none for every record
 * @param sort    the order, first key first; none for ID order
 * @param offset  how many matching records to skip, 0 or more
 * @param limit   the most records to return; 0 for all
 */
public record RecordQuery(String model, List<Filter> filters, List<Sort> sort, int offset, int limit) {

    /** How a filter compares a record's value with the filter's value. */
    public enum Op {
        /** Equal to the value. */
        EQ,
        /** Not equal to the value, or no value at all. */
        NE,
        /** Less than the value. */
        LT,
        /** Less than or equal to the value. */
        LTE,
        /** Greater than the value. */
        GT,
        /** Greater than or equal to the value. */
        GTE,
        /** Equal to one of the values (a list). */
        IN,
        /** TEXT: has the value as a part, ignoring case. */
        CONTAINS,
        /** TEXT: begins with the value, ignoring case. */
        STARTS_WITH,
        /** Has a value (no filter value). */
        PRESENT,
        /** Has no value (no filter value). */
        ABSENT
    }

    /**
     * One condition.
     *
     * @param field the field's name
     * @param op    how to compare
     * @param value what to compare with: a list for {@link Op#IN}, null for {@link Op#PRESENT} and {@link Op#ABSENT}
     */
    public record Filter(String field, Op op, Object value) {

        /** Requires a field and an operation. */
        public Filter {
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(op, "op");
        }

        /**
         * Whether a record's value for the field passes this filter.
         *
         * @param recordValue the value as stored; a list for a repeated field; null when there is none
         * @return true when it passes
         */
        public boolean test(Object recordValue) {
            boolean empty = recordValue == null || recordValue instanceof Collection<?> c && c.isEmpty();
            if (op == Op.ABSENT) {
                return empty;
            }
            if (op == Op.PRESENT) {
                return !empty;
            }
            if (empty) {
                return op == Op.NE;
            }
            if (recordValue instanceof Collection<?> values) {
                if (op == Op.NE) {
                    return values.stream().noneMatch(v -> same(v, value));
                }
                return values.stream().anyMatch(this::testOne);
            }
            return testOne(recordValue);
        }

        private boolean testOne(Object v) {
            return switch (op) {
                case EQ -> same(v, value);
                case NE -> !same(v, value);
                case LT -> compare(v, value) < 0;
                case LTE -> compare(v, value) <= 0;
                case GT -> compare(v, value) > 0;
                case GTE -> compare(v, value) >= 0;
                case IN -> value instanceof Collection<?> options && options.stream().anyMatch(o -> same(v, o));
                case CONTAINS -> v instanceof String s && value != null
                                 && lower(s).contains(lower(String.valueOf(value)));
                case STARTS_WITH -> v instanceof String s && value != null
                                    && lower(s).startsWith(lower(String.valueOf(value)));
                case PRESENT, ABSENT -> throw new IllegalStateException("handled in test");
            };
        }

        private static String lower(String s) {
            return s.toLowerCase(Locale.ROOT);
        }
    }

    /**
     * One sort key.
     *
     * @param field      the field's name
     * @param descending largest first
     */
    public record Sort(String field, boolean descending) {

        /** Requires a field. */
        public Sort {
            Objects.requireNonNull(field, "field");
        }
    }

    /** Copies the lists and requires a model; a negative offset or limit counts as 0. */
    public RecordQuery {
        Objects.requireNonNull(model, "model");
        filters = filters == null ? List.of() : List.copyOf(filters);
        sort = sort == null ? List.of() : List.copyOf(sort);
        offset = Math.max(0, offset);
        limit = Math.max(0, limit);
    }

    /**
     * Starts a query over every record of a model.
     *
     * @param model the entity model's ID
     * @return a builder
     */
    public static Builder of(String model) {
        return new Builder(model);
    }

    /**
     * Whether a record passes every filter.
     *
     * @param record a record of this query's model
     * @return true when it does
     */
    public boolean matches(Record record) {
        return filters.stream().allMatch(f -> f.test(record.values().get(f.field())));
    }

    /**
     * The order of the sort keys, then the record ID.
     *
     * @return a comparator for records of this query's model
     */
    public Comparator<Record> comparator() {
        Comparator<Record> order = (a, b) -> 0;
        for (Sort key : sort) {
            Comparator<Record> byKey = (a, b) -> {
                Object x = sortValue(a.values().get(key.field()));
                Object y = sortValue(b.values().get(key.field()));
                if (x == null || y == null) {
                    return x == null ? (y == null ? 0 : 1) : -1; // no value sorts last either way
                }
                int c = compare(x, y);
                return key.descending() ? -c : c;
            };
            order = order.thenComparing(byKey);
        }
        return order.thenComparing(Record::id);
    }

    /**
     * Applies the query to records in memory: filters, sorts and cuts out the page. What
     * {@link io.joshuasalcedo.schema.port.out.RecordRepository#query} does unless an adapter does it in its store.
     *
     * @param records every record of the model
     * @return the page
     */
    public RecordPage apply(Collection<Record> records) {
        List<Record> matching = records.stream().filter(this::matches).sorted(comparator()).toList();
        int from = Math.min(offset, matching.size());
        int to = limit == 0 ? matching.size() : (int) Math.min((long) from + limit, matching.size());
        return new RecordPage(matching.subList(from, to), matching.size(), offset, limit);
    }

    private static Object sortValue(Object value) {
        if (value instanceof List<?> list) {
            return list.isEmpty() ? null : list.getFirst();
        }
        return value;
    }

    private static boolean same(Object a, Object b) {
        if (a instanceof Number && b instanceof Number) {
            return compare(a, b) == 0;
        }
        return Objects.equals(a, b);
    }

    /** Numbers by value, anything else of one comparable type by its own order; otherwise unordered (0). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int compare(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            return decimal(x).compareTo(decimal(y));
        }
        if (a instanceof Comparable ca && b != null && a.getClass() == b.getClass()) {
            return ca.compareTo(b);
        }
        return a == null || b == null ? 0 : String.valueOf(a).compareTo(String.valueOf(b));
    }

    private static BigDecimal decimal(Number n) {
        return n instanceof BigDecimal d ? d : new BigDecimal(n.toString());
    }

    /** Builds a {@link RecordQuery}; nothing is checked until the platform runs it. */
    public static final class Builder {
        private final String model;
        private final List<Filter> filters = new ArrayList<>();
        private final List<Sort> sort = new ArrayList<>();
        private int offset;
        private int limit;

        private Builder(String model) {
            this.model = model;
        }

        /**
         * Adds a condition.
         *
         * @param field the field's name
         * @param op    how to compare
         * @param value what to compare with (a list for IN; ignored for PRESENT and ABSENT)
         * @return this builder
         */
        public Builder where(String field, Op op, Object value) {
            filters.add(new Filter(field, op, value));
            return this;
        }

        /**
         * Adds a condition that the field equals a value.
         *
         * @param field the field's name
         * @param value the value
         * @return this builder
         */
        public Builder where(String field, Object value) {
            return where(field, Op.EQ, value);
        }

        /**
         * Sorts by a field, smallest first; call again for the next key.
         *
         * @param field the field's name
         * @return this builder
         */
        public Builder sortBy(String field) {
            sort.add(new Sort(field, false));
            return this;
        }

        /**
         * Sorts by a field, largest first; call again for the next key.
         *
         * @param field the field's name
         * @return this builder
         */
        public Builder sortByDescending(String field) {
            sort.add(new Sort(field, true));
            return this;
        }

        /**
         * Returns one page.
         *
         * @param offset how many matching records to skip
         * @param limit  the most to return; 0 for all
         * @return this builder
         */
        public Builder page(int offset, int limit) {
            this.offset = offset;
            this.limit = limit;
            return this;
        }

        /** @return the query */
        public RecordQuery build() {
            return new RecordQuery(model, filters, sort, offset, limit);
        }
    }
}

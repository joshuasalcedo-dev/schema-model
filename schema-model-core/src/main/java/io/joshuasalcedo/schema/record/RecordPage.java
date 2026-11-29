package io.joshuasalcedo.schema.record;

import java.util.List;

/**
 * One page of a {@link RecordQuery}'s result.
 *
 * @param records the records on this page, in the query's order
 * @param total   how many records match in all, across every page
 * @param offset  the query's offset
 * @param limit   the query's limit; 0 when it asked for all
 */
public record RecordPage(List<Record> records, long total, int offset, int limit) {

    /** Copies the list so the page cannot change. */
    public RecordPage {
        records = records == null ? List.of() : List.copyOf(records);
    }

    /**
     * Whether more matching records come after this page.
     *
     * @return true when the next page has records
     */
    public boolean hasMore() {
        return offset + records.size() < total;
    }
}

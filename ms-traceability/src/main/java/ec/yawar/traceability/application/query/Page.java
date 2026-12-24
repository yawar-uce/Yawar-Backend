package ec.yawar.traceability.application.query;

import java.util.List;

/** One page of a list, numbered from 0. */
public record Page<T>(List<T> items, int page, int size, long totalItems) {

    /** Largest page of every list. */
    public static final int MAX_SIZE = 50;

    public int totalPages() {
        return (int) ((totalItems + size - 1) / size);
    }
}

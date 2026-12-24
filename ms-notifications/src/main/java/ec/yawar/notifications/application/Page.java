package ec.yawar.notifications.application;

import java.util.List;

/** @param page number of the page, from 0 */
public record Page<T>(List<T> items, int page, int size, long totalItems) {

    public int totalPages() {
        return Math.toIntExact((totalItems + size - 1) / size);
    }
}

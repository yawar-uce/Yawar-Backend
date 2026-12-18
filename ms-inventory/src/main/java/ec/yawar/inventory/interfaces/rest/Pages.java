package ec.yawar.inventory.interfaces.rest;

/** The paging arithmetic of the paged answers (units, history of a unit). */
final class Pages {

    private Pages() {
    }

    /** How many pages {@code totalItems} take at {@code size} per page; 0 when there is nothing. */
    static int count(long totalItems, int size) {
        return (int) ((totalItems + size - 1) / size);
    }
}

package ec.yawar.analytics.application.archive;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The two ports of the archive in memory, for the tests of the service: a file is the number of its events. */
public final class InMemoryArchive {

    private InMemoryArchive() {
    }

    /** A history that knows how many events each month has. */
    public static final class Events implements EventArchive {

        public final Map<YearMonth, Long> history = new LinkedHashMap<>();
        public final List<Path> files = new ArrayList<>();
        public int exports;

        @Override
        public long export(YearMonth month, Path target) {
            exports++;
            files.add(target);
            long events = history.getOrDefault(month, 0L);
            if (events > 0) {
                write(target, month + "=" + events);
            }
            return events;
        }

        @Override
        public void restore(Path file) {
            files.add(file);
            String[] parts = read(file).split("=");
            history.put(YearMonth.parse(parts[0]), Long.parseLong(parts[1]));
        }

        @Override
        public long count(YearMonth month) {
            return history.getOrDefault(month, 0L);
        }
    }

    /** A store that keeps the files by name. */
    public static final class Store implements ArchiveStore {

        public final Map<String, String> kept = new LinkedHashMap<>();
        public int saves;

        @Override
        public void save(String name, Path file) {
            saves++;
            kept.put(name, read(file));
        }

        @Override
        public boolean load(String name, Path target) {
            if (!kept.containsKey(name)) {
                return false;
            }
            write(target, kept.get(name));
            return true;
        }

        @Override
        public boolean exists(String name) {
            return kept.containsKey(name);
        }
    }

    private static void write(Path file, String text) {
        try {
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

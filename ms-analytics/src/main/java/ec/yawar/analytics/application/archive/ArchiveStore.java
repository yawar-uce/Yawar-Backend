package ec.yawar.analytics.application.archive;

import java.nio.file.Path;

/**
 * Where the archive files are kept: a folder, or a bucket. A file is whole or it is not there.
 *
 * <p>Every method throws {@link ArchiveException} with {@link ArchiveException.Reason#STORE_FAILED} when the place
 * cannot be reached.
 */
public interface ArchiveStore {

    /** Keeps the file under that name; a file with the same name is replaced. */
    void save(String name, Path file);

    /** Copies the file kept under that name to the target, replacing it; false when there is no such file. */
    boolean load(String name, Path target);

    boolean exists(String name);
}

package ec.yawar.analytics.infrastructure.archive;

import ec.yawar.analytics.application.archive.ArchiveStore;
import java.nio.file.Path;

/** The archive files in a folder of this machine. */
public class FolderArchiveStore implements ArchiveStore {

    public FolderArchiveStore(Path folder) {
    }

    @Override
    public void save(String name, Path file) {
    }

    @Override
    public boolean load(String name, Path target) {
        return false;
    }

    @Override
    public boolean exists(String name) {
        return false;
    }
}

package ec.yawar.analytics.infrastructure.archive;

import ec.yawar.analytics.application.archive.ArchiveException;
import ec.yawar.analytics.application.archive.ArchiveStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;

/**
 * The archive files in a folder of this machine: the store of local work. A file appears whole, with its name, or not
 * at all: it is copied next to its place under another name and then moved.
 */
public class FolderArchiveStore implements ArchiveStore {

    /** A plain file name: nothing that could leave the folder. */
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9.-]{0,99}");

    private final Path folder;

    public FolderArchiveStore(Path folder) {
        this.folder = folder.toAbsolutePath().normalize();
    }

    @Override
    public void save(String name, Path file) {
        Path place = place(name);
        Path arriving = folder.resolve(name + ".arriving");
        try {
            Files.createDirectories(folder);
            Files.copy(file, arriving, StandardCopyOption.REPLACE_EXISTING);
            Files.move(arriving, place, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw failed("save", name, e);
        }
    }

    @Override
    public boolean load(String name, Path target) {
        Path place = place(name);
        if (!Files.isRegularFile(place)) {
            return false;
        }
        try {
            Files.copy(place, target, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            throw failed("load", name, e);
        }
    }

    @Override
    public boolean exists(String name) {
        return Files.isRegularFile(place(name));
    }

    private Path place(String name) {
        if (name == null || !NAME.matcher(name).matches() || name.contains("..")) {
            throw new IllegalArgumentException("Not the name of an archive file");
        }
        return folder.resolve(name);
    }

    private static ArchiveException failed(String what, String name, IOException e) {
        return new ArchiveException(ArchiveException.Reason.STORE_FAILED,
                "Could not " + what + " " + name + " (" + e.getClass().getSimpleName() + ")", e);
    }
}

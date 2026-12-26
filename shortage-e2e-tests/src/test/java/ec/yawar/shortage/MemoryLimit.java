package ec.yawar.shortage;

import com.github.dockerjava.api.command.CreateContainerCmd;
import java.util.function.Consumer;

/**
 * The limit of memory of a container, the one of the local stack. In a class of its own on purpose: {@link
 * ShortageStack} starts its containers from other threads while its static initializer waits for them, and a lambda of
 * that class would make those threads wait for the initializer: neither would ever end.
 */
final class MemoryLimit {

    private MemoryLimit() {
    }

    static Consumer<CreateContainerCmd> mebibytes(int size) {
        return cmd -> cmd.getHostConfig().withMemory(size * 1024L * 1024);
    }
}

package rvn;

/**
 * Lifecycle contract for long-running background components managed by {@link Rvn}.
 *
 * @author wozza
 */
public interface Startable {

    void start() throws Exception;

    default void stop() {
    }
}
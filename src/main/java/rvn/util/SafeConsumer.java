package rvn.util;

import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 *
 * @author wozza
 */
public class SafeConsumer<T> implements Consumer<T> {

    protected Consumer<T> f;
    private Logger log = LoggerFactory.getLogger(this.getClass());

    public SafeConsumer(Consumer<T> f) {
        this.f = f;
    }

    @Override
    public void accept(T t) {
        try {
            f.accept(t);
        } catch (Throwable ex) {
            log.error(ex.getMessage(), ex);
        }
    }

}

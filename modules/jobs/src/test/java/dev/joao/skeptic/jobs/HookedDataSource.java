package dev.joao.skeptic.jobs;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * A data source that runs a hook just before one chosen statement is prepared, on the connection that will run it.
 * Tests use it to put another writer's change in the exact gap between a read and a write, or to make one
 * statement fail, without threads or timing.
 */
final class HookedDataSource extends DelegatingDataSource {

    /** What the hook does with the real connection. Throwing an {@link SQLException} fails the statement. */
    @FunctionalInterface
    interface Hook {
        void run(Connection connection) throws SQLException;
    }

    private record Armed(Predicate<String> sql, Hook hook) {}

    private final AtomicReference<@Nullable Armed> armed = new AtomicReference<>();

    HookedDataSource(DataSource target) {
        super(target);
    }

    /** Runs {@code hook} once, before the next statement whose SQL matches. */
    void once(Predicate<String> sql, Hook hook) {
        armed.set(new Armed(sql, hook));
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection real = obtainTargetDataSource().getConnection();
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    if (method.getName().startsWith("prepare") && args != null && args[0] instanceof String sql) {
                        Armed current = armed.get();
                        if (current != null && current.sql().test(sql) && armed.compareAndSet(current, null)) {
                            current.hook().run(real);
                        }
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}

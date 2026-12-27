package io.github.colamong.naite.jdbc;

import io.github.colamong.naite.HistoryModel;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.StorageContract;
import io.github.colamong.naite.TestDatabase;
import io.github.colamong.naite.spi.BundleStorage;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/** Servers take turns, so what each of them remembers is almost always out of date. */
class SeveralServersTest extends StorageContract {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    private static final int SERVERS = 3;

    @BeforeAll
    static void createTables() {
        Naite.createSchema(DATABASE.dataSource());
    }

    @Override
    protected Naite.Builder newNaite() {
        return Naite.using(takingTurns());
    }

    @Test
    void matchesFullCopies() {
        new HistoryModel(newNaite().build(), bundle, 7).run(1_000);
    }

    private static BundleStorage takingTurns() {
        List<BundleStorage> servers = Stream.generate(
                        () -> new PostgresStorage(DATABASE.dataSource()).withHeadCache(1 << 20))
                .limit(SERVERS)
                .toList();
        AtomicInteger calls = new AtomicInteger();
        return (BundleStorage) Proxy.newProxyInstance(
                BundleStorage.class.getClassLoader(), new Class<?>[] {BundleStorage.class}, (self, method, args) -> {
                    try {
                        return method.invoke(servers.get(calls.getAndIncrement() % SERVERS), args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}

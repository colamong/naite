package io.github.colamong.naite.jdbc;

import io.github.colamong.naite.Naite;
import io.github.colamong.naite.StorageContract;
import io.github.colamong.naite.TestDatabase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.RegisterExtension;

class PostgresWithoutHeadCacheTest extends StorageContract {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    @BeforeAll
    static void createTables() {
        Naite.createSchema(DATABASE.dataSource());
    }

    @Override
    protected Naite.Builder newNaite() {
        return Naite.jdbc(DATABASE.dataSource()).headCacheBytes(0);
    }
}

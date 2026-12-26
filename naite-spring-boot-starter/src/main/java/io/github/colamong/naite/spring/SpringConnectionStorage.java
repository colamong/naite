package io.github.colamong.naite.spring;

import io.github.colamong.naite.Retention;
import io.github.colamong.naite.StorageException;
import io.github.colamong.naite.VersionInfo;
import io.github.colamong.naite.jdbc.PostgresStorage;
import io.github.colamong.naite.spi.BundleStorage;
import io.github.colamong.naite.spi.ContentHint;
import io.github.colamong.naite.spi.StoredVersion;
import io.github.colamong.naite.spi.WriteSession;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Works inside the current Spring transaction, or in a transaction of its own if there is none. */
final class SpringConnectionStorage implements BundleStorage {

    private final DataSource dataSource;
    private final BundleStorage storage;

    /**
     * Transaction managers bind connections to the data source behind a transaction-aware proxy. The proxy would hand
     * out the connection of the caller as if it were a new one, and its transaction would be committed too early.
     */
    SpringConnectionStorage(DataSource dataSource) {
        this.dataSource = dataSource instanceof TransactionAwareDataSourceProxy proxy
                ? Objects.requireNonNull(proxy.getTargetDataSource())
                : dataSource;
        this.storage = new PostgresStorage(this.dataSource);
    }

    /**
     * A connection is bound to this data source only while a transaction uses it. A transaction of another data
     * source leaves nothing to join, or a connection that commits by itself.
     */
    private <R> R call(Function<BundleStorage, R> work) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.hasResource(dataSource)) {
            return work.apply(storage);
        }
        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            return work.apply(connection.getAutoCommit() ? storage : storage.on(connection));
        } catch (SQLException e) {
            throw new StorageException("cannot use the connection of the transaction", e);
        } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
        }
    }

    @Override
    public <R> R write(String bundle, long expectedVersion, ContentHint hint, Function<WriteSession, R> work) {
        return call(joined -> joined.write(bundle, expectedVersion, hint, work));
    }

    @Override
    public Optional<StoredVersion> load(String bundle, OptionalLong version) {
        return call(joined -> joined.load(bundle, version));
    }

    @Override
    public List<VersionInfo> versions(String bundle, long fromVersion, int limit) {
        return call(joined -> joined.versions(bundle, fromVersion, limit));
    }

    @Override
    public List<String> bundles(String after, int limit) {
        return call(joined -> joined.bundles(after, limit));
    }

    @Override
    public int prune(String bundle, Retention retention, Instant now) {
        return call(joined -> joined.prune(bundle, retention, now));
    }

    @Override
    public BundleStorage on(Connection connection) {
        return storage.on(connection);
    }
}

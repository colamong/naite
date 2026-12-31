package io.github.colamong.naite.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.StorageException;
import io.github.colamong.naite.TestDatabase;
import io.github.colamong.naite.spi.BundleStorage;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

class NaiteAutoConfigurationTest {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    private final String bundle = "bundle-" + UUID.randomUUID();

    private final ApplicationContextRunner runner = ownDataSource(DATABASE.dataSource());

    private static ApplicationContextRunner ownDataSource(DataSource dataSource) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class,
                        DataSourceTransactionManagerAutoConfiguration.class,
                        TransactionAutoConfiguration.class,
                        NaiteAutoConfiguration.class))
                .withBean(DataSource.class, () -> dataSource, definition -> definition.setDestroyMethodName(""));
    }

    @AfterEach
    void dropTables() throws Exception {
        DATABASE.execute("DROP TABLE IF EXISTS naite_history, naite_head, naite_bundle");
    }

    @Test
    void worksWithNothingButADataSource() {
        runner.run(context -> {
            Naite naite = context.getBean(Naite.class);
            assertThat(naite.save(bundle, 0, Map.of("a", "1"))).isEqualTo(1);
            assertThat(naite.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "1"));
        });
    }

    @Test
    void backsOffWithoutADataSourceOrWithAnotherNaite() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(NaiteAutoConfiguration.class))
                .run(context -> assertThat(context).doesNotHaveBean(Naite.class));
        Naite own = Naite.inMemory().build();
        runner.withBean(Naite.class, () -> own)
                .run(context -> assertThat(context.getBean(Naite.class)).isSameAs(own));
    }

    @Test
    void leavesTheTablesToAMigrationToolWhenAskedTo() {
        runner.withPropertyValues("naite.schema.create=false").run(context -> {
            Naite naite = context.getBean(Naite.class);
            assertThatExceptionOfType(StorageException.class).isThrownBy(() -> naite.latest(bundle));
        });
    }

    @Test
    void prunesAsConfigured() {
        runner.withPropertyValues(
                        "naite.retention.max-versions=2",
                        "naite.retention.max-age=90d",
                        "naite.retention.min-versions=1")
                .run(context -> {
                    Naite naite = context.getBean(Naite.class);
                    for (int version = 0; version < 4; version++) {
                        naite.save(bundle, version, Map.of("a", "text " + version));
                    }
                    assertThat(naite.versions(bundle)).extracting("version").containsExactly(4L, 3L);
                });
        runner.withPropertyValues("naite.retention.max-versions=2").run(context -> {
            Naite naite = context.getBean(Naite.class);
            for (int version = 0; version < 4; version++) {
                naite.save(bundle + "-count", version, Map.of("a", "text " + version));
            }
            assertThat(naite.versions(bundle + "-count")).extracting("version").containsExactly(4L, 3L);
        });
        runner.withPropertyValues("naite.retention.max-age=90d").run(context -> {
            Naite naite = context.getBean(Naite.class);
            naite.save(bundle + "-age", 0, Map.of("a", "1"));
            naite.save(bundle + "-age", 1, Map.of("a", "2"));
            assertThat(naite.versions(bundle + "-age")).hasSize(2);
        });
        runner.withPropertyValues("naite.retention.max-versions=0")
                .run(context -> assertThat(context).hasFailed());
    }

    /** If it were ignored, versions would pile up without anyone noticing. */
    @Test
    void refusesTheOldNameOfMaxVersions() {
        for (String name : List.of("naite.retention.keep-last", "naite.retention.keepLast")) {
            runner.withPropertyValues(name + "=100").run(context -> assertThat(context)
                    .hasFailed()
                    .getFailure()
                    .rootCause()
                    .hasMessageContaining("naite.retention.max-versions"));
        }
        runner.withBean(Naite.class, () -> Naite.inMemory().build())
                .withPropertyValues("naite.retention.keep-last=100")
                .run(context -> assertThat(context).hasFailed());
        runner.withInitializer(context ->
                        context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
                .withPropertyValues("naite.retention.keep-last=100")
                .run(context -> assertThatExceptionOfType(BeanCreationException.class)
                        .isThrownBy(() -> context.getBean(Naite.class))
                        .havingRootCause()
                        .withMessageContaining("naite.retention.max-versions"));
    }

    /** Otherwise a wrong setting could leave tables behind, or be hidden by a database that does not answer. */
    @Test
    void refusesWrongSettingsBeforeItTouchesTheDatabase() {
        ApplicationContextRunner untouched = ownDataSource(new AbstractDataSource() {
            @Override
            public Connection getConnection() {
                throw new AssertionError("asked for a connection");
            }

            @Override
            public Connection getConnection(String user, String password) {
                return getConnection();
            }
        });
        untouched.run(context -> assertThat(context).hasFailed().getFailure().hasRootCauseInstanceOf(AssertionError.class));
        for (String[] wrong : new String[][] {
            {"naite.retention.max-versions=0"},
            {"naite.retention.min-versions=0"},
            {"naite.retention.max-age=0d"},
            {"naite.retention.max-versions=2", "naite.retention.min-versions=3"},
            {"naite.limits.document-size=17MB"},
            {"naite.head-cache=-1"}
        }) {
            untouched
                    .withPropertyValues(wrong)
                    .run(context -> assertThat(context)
                            .hasFailed()
                            .getFailure()
                            .hasRootCauseInstanceOf(IllegalArgumentException.class));
        }
    }

    @Test
    void prunesByAgeAsConfigured() {
        runner.withPropertyValues("naite.retention.max-age=1ms").run(context -> {
            Naite naite = context.getBean(Naite.class);
            naite.save(bundle, 0, Map.of("a", "1"));
            naite.save(bundle, 1, Map.of("a", "2"));
            Thread.sleep(10);
            naite.save(bundle, 2, Map.of("a", "3"));
            assertThat(naite.versions(bundle)).extracting("version").containsExactly(3L, 2L);
        });
    }

    @Test
    void keepsAMinimumAsConfigured() {
        runner.withPropertyValues("naite.retention.max-age=1ms", "naite.retention.min-versions=3").run(context -> {
            Naite naite = context.getBean(Naite.class);
            for (int version = 0; version < 5; version++) {
                naite.save(bundle, version, Map.of("a", "text " + version));
                Thread.sleep(5);
            }
            assertThat(naite.versions(bundle)).extracting("version").containsExactly(5L, 4L, 3L);
        });
        runner.withPropertyValues("naite.retention.min-versions=3").run(context -> {
            Naite naite = context.getBean(Naite.class);
            for (int version = 0; version < 5; version++) {
                naite.save(bundle + "-alone", version, Map.of("a", "text " + version));
            }
            assertThat(naite.versions(bundle + "-alone")).hasSize(5);
        });
        runner.withPropertyValues(
                        "naite.retention.max-versions=4",
                        "naite.retention.max-age=1ms",
                        "naite.retention.min-versions=3")
                .run(context -> {
                    Naite naite = context.getBean(Naite.class);
                    for (int version = 0; version < 5; version++) {
                        naite.save(bundle + "-all", version, Map.of("a", "text " + version));
                        Thread.sleep(5);
                    }
                    assertThat(naite.versions(bundle + "-all")).extracting("version").containsExactly(5L, 4L, 3L);
                });
        runner.withPropertyValues("naite.retention.max-versions=2", "naite.retention.min-versions=3")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .hasMessageContaining("minimum of 3"));
    }

    @Test
    void countsAnAgeWithoutAUnitInDays() {
        runner.withPropertyValues("naite.retention.max-age=90")
                .run(context -> assertThat(context.getBean(NaiteProperties.class).retention().maxAge())
                        .isEqualTo(Duration.ofDays(90)));
        runner.withPropertyValues("naite.retention.max-age=12h")
                .run(context -> assertThat(context.getBean(NaiteProperties.class).retention().maxAge())
                        .isEqualTo(Duration.ofHours(12)));
    }

    /** The rows are damaged on purpose: only a server that remembers the version does not notice. */
    @Test
    void remembersLatestVersionsAsConfigured() {
        String damage = "UPDATE naite_head SET content = '\\x00'";
        runner.run(context -> {
            Naite naite = context.getBean(Naite.class);
            naite.save(bundle, 0, Map.of("a", "1"));
            DATABASE.execute(damage);
            assertThat(naite.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "1"));
        });
        runner.withPropertyValues("naite.head-cache=0").run(context -> {
            Naite naite = context.getBean(Naite.class);
            naite.save(bundle + "-off", 0, Map.of("a", "1"));
            DATABASE.execute(damage);
            assertThatExceptionOfType(CorruptedVersionException.class)
                    .isThrownBy(() -> naite.latest(bundle + "-off"));
        });
    }

    @Test
    void limitsSizesAsConfigured() {
        runner.withPropertyValues("naite.limits.document-size=1KB", "naite.limits.bundle-size=2KB")
                .run(context -> {
                    Naite naite = context.getBean(Naite.class);
                    String text = "x".repeat(1024);
                    naite.save(bundle, 0, Map.of("a", text, "b", text));
                    assertThatIllegalArgumentException().isThrownBy(() -> naite.save(bundle, 1, Map.of("a", text + "x")));
                    assertThatIllegalArgumentException()
                            .isThrownBy(() -> naite.diff(Map.of(), Map.of("a", text, "b", text, "c", "x")));
                });
        runner.withPropertyValues("naite.limits.document-size=17MB")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void takesPartInTheTransactionOfTheCaller() {
        runner.withUserConfiguration(Services.class).run(context -> {
            Naite naite = context.getBean(Naite.class);
            Service service = context.getBean(Service.class);
            assertThatIllegalStateException().isThrownBy(() -> service.saveAndFail(bundle));
            assertThat(naite.latest(bundle)).isEmpty();
            assertThat(service.saveAndRead(bundle)).isEqualTo("1");
            assertThat(naite.latest(bundle)).isPresent();
        });
    }

    @Test
    void readsAndPrunesInTheTransactionOfTheCaller() {
        runner.run(context -> {
            Naite naite = context.getBean(Naite.class);
            TransactionTemplate transaction = context.getBean(TransactionTemplate.class);
            naite.save(bundle, 0, Map.of("a", "1"));
            transaction.executeWithoutResult(status -> {
                naite.save(bundle, 1, Map.of("a", "2"));
                assertThat(naite.versions(bundle)).hasSize(2);
                assertThat(naite.bundles()).contains(bundle);
                assertThat(naite.read(bundle, 2).documents()).containsEntry("a", "2");
                assertThat(naite.versions(bundle, "a")).extracting("version").containsExactly(2L, 1L);
                assertThat(naite.blame(bundle, "a", 2)).hasSize(1);
                assertThat(naite.prune(bundle, Retention.maxVersions(1))).isEqualTo(1);
                status.setRollbackOnly();
            });
            assertThat(naite.versions(bundle)).extracting("version").containsExactly(1L);
        });
    }

    /** A method with a default would work without the storage behind it, only slower or outside the transaction. */
    @Test
    void passesOnEveryQuestionToTheStorage() {
        assertThat(BundleStorage.class.getMethods()).allSatisfy(method ->
                assertThat(SpringConnectionStorage.class.getMethod(method.getName(), method.getParameterTypes())
                                .getDeclaringClass())
                        .as(method.getName())
                        .isEqualTo(SpringConnectionStorage.class));
    }

    /** Such a proxy lets libraries that ask for a connection themselves join; Spring binds to what is behind it. */
    @Test
    void takesPartInTheTransactionBehindATransactionAwareProxy() {
        ownDataSource(new TransactionAwareDataSourceProxy(DATABASE.dataSource())).run(context -> {
            Naite naite = context.getBean(Naite.class);
            DataSource dataSource = context.getBean(DataSource.class);
            naite.save(bundle, 0, Map.of("a", "1"));
            context.getBean(TransactionTemplate.class).executeWithoutResult(status -> {
                try (Connection connection = dataSource.getConnection();
                        Statement statement = connection.createStatement()) {
                    statement.execute("UPDATE naite_bundle SET head_author = 'the application'");
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
                naite.save(bundle, 1, Map.of("a", "2"));
                status.setRollbackOnly();
            });
            assertThat(naite.versions(bundle)).extracting("version").containsExactly(1L);
            assertThat(naite.versions(bundle).getFirst().author()).isEmpty();
        });
    }

    /** Joining would leave the version uncommitted, or fail. */
    @Test
    void commitsByItselfInATransactionOfAnotherDataSource() {
        runner.run(context -> {
            Naite naite = context.getBean(Naite.class);
            DataSource other = new DelegatingDataSource(DATABASE.dataSource());
            TransactionTemplate foreign = new TransactionTemplate(new JdbcTransactionManager(other));
            foreign.executeWithoutResult(status -> {
                naite.save(bundle, 0, Map.of("a", "1"));
                new JdbcTemplate(DATABASE.dataSource()).queryForObject("SELECT 1", Integer.class);
                naite.save(bundle, 1, Map.of("a", "2"));
                status.setRollbackOnly();
            });
            assertThat(naite.versions(bundle)).hasSize(2);
        });
    }

    @Configuration(proxyBeanMethods = false)
    static class Services {

        @Bean
        Service service(Naite naite) {
            return new Service(naite);
        }
    }

    static class Service {

        private final Naite naite;

        Service(Naite naite) {
            this.naite = naite;
        }

        @Transactional
        public void saveAndFail(String bundle) {
            naite.save(bundle, 0, Map.of("a", "1"));
            throw new IllegalStateException("after saving");
        }

        @Transactional
        public String saveAndRead(String bundle) {
            naite.save(bundle, 0, Map.of("a", "1"));
            return naite.latest(bundle).orElseThrow().documents().get("a");
        }
    }
}

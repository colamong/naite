package io.github.colamong.naite.spring;

import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/** Provides a {@link Naite} that takes part in Spring transactions. Backs off if the application has its own. */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@ConditionalOnSingleCandidate(DataSource.class)
@EnableConfigurationProperties(NaiteProperties.class)
public class NaiteAutoConfiguration {

    /** Refuses the old name of a setting even if the application has its own {@link Naite}. */
    NaiteAutoConfiguration(Environment environment) {
        refuseOldName(environment);
    }

    @Bean
    @ConditionalOnMissingBean
    Naite naite(DataSource dataSource, NaiteProperties properties) {
        Naite.Builder builder = Naite.using(new SpringConnectionStorage(dataSource))
                .maxDocumentBytes(Math.toIntExact(properties.limits().documentSize().toBytes()))
                .maxBundleBytes(properties.limits().bundleSize().toBytes())
                .headCacheBytes(properties.headCache().toBytes());
        retention(properties.retention()).ifPresent(builder::retention);
        Naite naite = builder.build();
        // Last, so that wrong settings leave the database alone.
        if (properties.schema().create()) {
            Naite.createSchema(dataSource);
        }
        return naite;
    }

    /** Ignoring it would keep every version, and nobody would notice. */
    private static void refuseOldName(Environment environment) {
        String name = "naite.retention.keep-last";
        Binder.get(environment).bind(name, String.class).ifBound(value -> {
            throw new InvalidConfigurationPropertyValueException(
                    name, value, "It is called naite.retention.max-versions since naite 0.3.0.");
        });
    }

    private static Optional<Retention> retention(NaiteProperties.Retention limits) {
        Optional<Retention> maximum = Optional.ofNullable(limits.maxVersions()).map(Retention::maxVersions);
        if (limits.maxAge() != null) {
            maximum = Optional.of(maximum.map(retention -> retention.andMaxAge(limits.maxAge()))
                    .orElseGet(() -> Retention.maxAge(limits.maxAge())));
        }
        if (limits.minVersions() == null) {
            return maximum;
        }
        // Without a maximum, nothing is removed, but a wrong minimum fails all the same.
        Retention withMinimum =
                maximum.orElseGet(() -> Retention.maxVersions(Integer.MAX_VALUE)).andMinVersions(limits.minVersions());
        return maximum.map(retention -> withMinimum);
    }
}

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

    @Bean
    @ConditionalOnMissingBean
    Naite naite(DataSource dataSource, NaiteProperties properties, Environment environment) {
        refuseOldName(environment);
        if (properties.schema().create()) {
            Naite.createSchema(dataSource);
        }
        Naite.Builder builder = Naite.using(new SpringConnectionStorage(dataSource))
                .maxDocumentBytes(Math.toIntExact(properties.limits().documentSize().toBytes()))
                .maxBundleBytes(properties.limits().bundleSize().toBytes());
        retention(properties.retention()).ifPresent(builder::retention);
        return builder.build();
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
        if (limits.maxVersions() == null && limits.maxAge() == null && limits.minVersions() == null) {
            return Optional.empty();
        }
        // The highest maximum removes nothing. It lets a wrong minimum fail even if nothing else is set.
        Retention retention =
                Retention.maxVersions(Optional.ofNullable(limits.maxVersions()).orElse(Integer.MAX_VALUE));
        if (limits.maxAge() != null) {
            retention = retention.andMaxAge(limits.maxAge());
        }
        if (limits.minVersions() != null) {
            retention = retention.andMinVersions(limits.minVersions());
        }
        return Optional.of(retention);
    }
}

package io.github.colamong.naite.spring;

import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import java.util.OptionalInt;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;

/** Provides a {@link Naite} that takes part in Spring transactions. Backs off if the application has its own. */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@ConditionalOnSingleCandidate(DataSource.class)
@EnableConfigurationProperties(NaiteProperties.class)
public class NaiteAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Naite naite(DataSource dataSource, NaiteProperties properties) {
        if (properties.schema().create()) {
            Naite.createSchema(dataSource);
        }
        Naite.Builder builder = Naite.using(new SpringConnectionStorage(dataSource));
        NaiteProperties.Retention limits = properties.retention();
        if (limits.keepLast() != null || limits.maxAge() != null) {
            builder.retention(new Retention(
                    limits.keepLast() == null ? OptionalInt.empty() : OptionalInt.of(limits.keepLast()),
                    Optional.ofNullable(limits.maxAge())));
        }
        return builder.build();
    }
}

package io.github.colamong.naite.spring;

import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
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
        Naite.Builder builder = Naite.using(new SpringConnectionStorage(dataSource))
                .maxDocumentBytes(Math.toIntExact(properties.limits().documentSize().toBytes()))
                .maxBundleBytes(properties.limits().bundleSize().toBytes());
        retention(properties.retention()).ifPresent(builder::retention);
        return builder.build();
    }

    private static Optional<Retention> retention(NaiteProperties.Retention limits) {
        Optional<Retention> count = Optional.ofNullable(limits.keepLast()).map(Retention::keepLast);
        if (limits.maxAge() == null) {
            return count;
        }
        return Optional.of(count.map(retention -> retention.andMaxAge(limits.maxAge()))
                .orElseGet(() -> Retention.maxAge(limits.maxAge())));
    }
}

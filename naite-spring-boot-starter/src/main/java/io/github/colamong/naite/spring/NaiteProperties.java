package io.github.colamong.naite.spring;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of naite.
 *
 * @param schema how the tables are created
 * @param retention which versions to keep; without any limit, all of them
 */
@ConfigurationProperties("naite")
public record NaiteProperties(@DefaultValue Schema schema, @DefaultValue Retention retention) {

    /**
     * How the tables are created.
     *
     * @param create whether to create missing tables at startup; turn it off when a migration tool creates them
     */
    public record Schema(@DefaultValue("true") boolean create) {}

    /**
     * Which versions to keep. After each save, versions that break any of the limits are removed.
     *
     * @param keepLast how many of the newest versions to keep
     * @param maxAge how long to keep versions
     */
    public record Retention(Integer keepLast, Duration maxAge) {}
}

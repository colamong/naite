package io.github.colamong.naite.spring;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.convert.DurationUnit;
import org.springframework.util.unit.DataSize;

/**
 * Settings of naite.
 *
 * @param schema how the tables are created
 * @param retention which versions to keep; without any limit, all of them
 * @param limits how long documents may be
 */
@ConfigurationProperties("naite")
public record NaiteProperties(
        @DefaultValue Schema schema, @DefaultValue Retention retention, @DefaultValue Limits limits) {

    /**
     * How the tables are created.
     *
     * @param create whether to create missing tables at startup; turn it off when a migration tool creates them
     */
    public record Schema(@DefaultValue("true") boolean create) {}

    /**
     * Which versions to keep. After each save, versions that break any of the limits are removed.
     *
     * @param maxVersions how many of the newest versions may stay
     * @param maxAge how long to keep versions after a newer one replaced them; a number without a unit counts days
     */
    public record Retention(Integer maxVersions, @DurationUnit(ChronoUnit.DAYS) Duration maxAge) {}

    /**
     * How long documents may be in UTF-8. Lower the limits if people you do not trust send you documents. The defaults
     * are also the highest values.
     *
     * @param documentSize the most for a document that is new or changed
     * @param bundleSize the most for all documents of a bundle together
     */
    public record Limits(@DefaultValue("16MB") DataSize documentSize, @DefaultValue("64MB") DataSize bundleSize) {}
}

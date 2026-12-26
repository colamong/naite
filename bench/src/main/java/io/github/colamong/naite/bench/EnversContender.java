package io.github.colamong.naite.bench;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Index;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.hibernate.envers.AuditReader;
import org.hibernate.envers.AuditReaderFactory;
import org.hibernate.envers.Audited;
import org.hibernate.envers.RevisionEntity;
import org.hibernate.envers.RevisionListener;
import org.hibernate.envers.RevisionNumber;
import org.hibernate.envers.RevisionTimestamp;
import org.hibernate.envers.query.AuditEntity;

/**
 * Hibernate Envers with one entity per document. A save writes only the documents that changed, and its revision
 * holds the bundle and its version.
 */
final class EnversContender implements Contender {

    enum Strategy {
        /** Rows are only inserted. */
        DEFAULT("envers-default", "org.hibernate.envers.strategy.internal.DefaultAuditStrategy"),
        /** Rows also know where they end, which makes reading old versions faster and saving slower. */
        VALIDITY("envers-validity", "org.hibernate.envers.strategy.internal.ValidityAuditStrategy");

        private final String label;
        private final String type;

        Strategy(String label, String type) {
            this.label = label;
            this.type = type;
        }
    }

    record DocId(String bundle, String docKey) implements Serializable {}

    @Entity(name = "Doc")
    @Table(name = "doc")
    @IdClass(DocId.class)
    @Audited
    static class Doc {

        @Id
        String bundle;

        @Id
        @Column(name = "doc_key", length = 1024)
        String docKey;

        @Column(columnDefinition = "text")
        String text;

        Doc() {}

        Doc(String bundle, String docKey, String text) {
            this.bundle = bundle;
            this.docKey = docKey;
            this.text = text;
        }
    }

    /** The unique index settles races between saves. */
    @Entity(name = "Revision")
    @Table(
            name = "revision",
            indexes = @Index(name = "revision_version", columnList = "bundle, version", unique = true))
    @RevisionEntity(NameRevision.class)
    static class Revision {

        @Id
        @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "revision_seq")
        @SequenceGenerator(name = "revision_seq", allocationSize = 50)
        @RevisionNumber
        long id;

        @RevisionTimestamp
        long createdAt;

        String bundle;
        long version;
        String author;
        String message;
    }

    /** Envers creates this class itself, so what it needs travels with the thread. */
    public static final class NameRevision implements RevisionListener {

        private static final ThreadLocal<Revision> CURRENT = new ThreadLocal<>();

        @Override
        public void newRevision(Object revisionEntity) {
            Revision revision = (Revision) revisionEntity;
            revision.bundle = CURRENT.get().bundle;
            revision.version = CURRENT.get().version;
        }
    }

    private static final int BATCH = 50;

    private final Database database;
    private final Strategy strategy;
    private SessionFactory sessions;

    EnversContender(Database database, Strategy strategy) {
        this.database = database;
        this.strategy = strategy;
    }

    @Override
    public String name() {
        return strategy.label;
    }

    @Override
    public void reset() {
        if (sessions != null) {
            sessions.close();
        }
        database.reset();
        Configuration configuration = new Configuration();
        configuration.addAnnotatedClass(Doc.class).addAnnotatedClass(Revision.class);
        configuration.getProperties().put("hibernate.connection.datasource", database.dataSource());
        configuration
                .setProperty("hibernate.hbm2ddl.auto", "create")
                .setProperty("hibernate.jdbc.batch_size", String.valueOf(BATCH))
                .setProperty("hibernate.order_inserts", "true")
                .setProperty("hibernate.order_updates", "true")
                // Without it, the validity strategy fails when a removed document comes back.
                .setProperty("org.hibernate.envers.allow_identifier_reuse", "true")
                .setProperty("org.hibernate.envers.audit_strategy", strategy.type);
        sessions = configuration.buildSessionFactory();
        // Hibernate starts these keys with other columns, so that reading one bundle would scan the whole table.
        database.execute("ALTER TABLE doc DROP CONSTRAINT doc_pkey, ADD PRIMARY KEY (bundle, doc_key)");
        database.execute("ALTER TABLE doc_aud DROP CONSTRAINT doc_aud_pkey, ADD PRIMARY KEY (bundle, doc_key, rev)");
    }

    @SuppressWarnings("deprecation") // The only way to create a revision when no document changed.
    @Override
    public long save(String bundle, long expected, Map<String, String> state, Set<String> changedKeys) {
        Revision revision = new Revision();
        revision.bundle = bundle;
        revision.version = expected + 1;
        NameRevision.CURRENT.set(revision);
        try {
            sessions.inTransaction(session -> {
                // Creates a revision even if no document changed.
                AuditReaderFactory.get(session).getCurrentRevision(Revision.class, true);
                List<String> keys = List.copyOf(changedKeys);
                // One query for all of them. The list has null for those that do not exist.
                List<Doc> docs = session.findMultiple(
                        Doc.class, keys.stream().map(key -> new DocId(bundle, key)).toList());
                for (int i = 0; i < keys.size(); i++) {
                    String key = keys.get(i);
                    String text = state.get(key);
                    Doc doc = docs.get(i);
                    if (text == null) {
                        session.remove(doc);
                    } else if (doc == null) {
                        session.persist(new Doc(bundle, key, text));
                    } else {
                        doc.text = text;
                    }
                }
            });
            return expected + 1;
        } finally {
            NameRevision.CURRENT.remove();
        }
    }

    /** From the live table, which is the fastest way. */
    @Override
    public Map<String, String> latest(String bundle) {
        return sessions.fromSession(session -> texts(session.createQuery("from Doc where bundle = :bundle", Doc.class)
                .setParameter("bundle", bundle)
                .setReadOnly(true)
                .getResultList()));
    }

    @Override
    public Map<String, String> read(String bundle, long version) {
        return withReader((session, reader) -> texts(at(reader, bundle, revision(session, bundle, version), null)));
    }

    @Override
    public int list(String bundle) {
        return sessions.fromSession(session -> session.createQuery(
                        "select version, createdAt, author, message from Revision where bundle = :bundle order by version desc",
                        Object[].class)
                .setParameter("bundle", bundle)
                .getResultList()
                .size());
    }

    /** Reads only the documents that changed in between. */
    @Override
    public int diff(String bundle, long before, long after) {
        return withReader((session, reader) -> {
            long first = revision(session, bundle, before);
            long last = revision(session, bundle, after);
            List<?> keys = reader.createQuery()
                    .forRevisionsOfEntity(Doc.class, false, true)
                    .addProjection(AuditEntity.property("docKey").distinct())
                    .add(AuditEntity.property("bundle").eq(bundle))
                    .add(AuditEntity.revisionNumber().gt(first))
                    .add(AuditEntity.revisionNumber().le(last))
                    .getResultList();
            if (keys.isEmpty()) {
                return 0;
            }
            return Corpus.changedKeys(
                            texts(at(reader, bundle, first, keys)), texts(at(reader, bundle, last, keys)))
                    .size();
        });
    }

    private static long revision(Session session, String bundle, long version) {
        return session.createQuery("select id from Revision where bundle = :bundle and version = :version", Long.class)
                .setParameter("bundle", bundle)
                .setParameter("version", version)
                .getSingleResult();
    }

    private static List<Doc> at(AuditReader reader, String bundle, long revision, List<?> keys) {
        var query = reader.createQuery()
                .forEntitiesAtRevision(Doc.class, revision)
                .add(AuditEntity.property("bundle").eq(bundle));
        if (keys != null) {
            query.add(AuditEntity.property("docKey").in(keys));
        }
        List<Doc> docs = new ArrayList<>();
        for (Object doc : query.getResultList()) {
            docs.add((Doc) doc);
        }
        return docs;
    }

    private static Map<String, String> texts(List<Doc> docs) {
        Map<String, String> texts = new HashMap<>();
        docs.forEach(doc -> texts.put(doc.docKey, doc.text));
        return texts;
    }

    private interface Reading<R> {
        R apply(Session session, AuditReader reader);
    }

    private <R> R withReader(Reading<R> reading) {
        Function<Session, R> work = session -> reading.apply(session, AuditReaderFactory.get(session));
        return sessions.fromSession(work);
    }

    /** The API of Envers only reads. */
    @Override
    public boolean canPrune() {
        return false;
    }

    @Override
    public void vacuumIfDue() {
        database.vacuumIfDue();
    }

    @Override
    public long sizeBytes() {
        return database.sizeBytes();
    }

    /** Without the live table, which the application may keep whatever tool it uses. */
    @Override
    public long historyBytes() {
        return database.sizeBytes("doc");
    }

    @Override
    public void close() {
        if (sessions != null) {
            sessions.close();
        }
        database.close();
    }
}

package io.github.colamong.naite.spi;

import java.util.List;

/**
 * The rows that rebuild one version. Do not modify the arrays: the storage may keep them.
 *
 * @param headDocs the latest documents, or empty if {@code rows} starts with a keyframe
 * @param rows newest first, ending with the requested version; empty if that is the latest
 */
public record StoredVersion(Head head, List<HeadContent> headDocs, List<HistoryRow> rows) {}

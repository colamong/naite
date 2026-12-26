package io.github.colamong.naite.spi;

/** A document of the latest version with its compressed content. */
public record HeadContent(HeadDoc doc, byte[] content) {}

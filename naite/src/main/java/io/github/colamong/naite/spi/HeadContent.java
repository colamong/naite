package io.github.colamong.naite.spi;

/** A document of the latest version with its compressed content. Do not modify the array: a storage may keep it. */
public record HeadContent(HeadDoc doc, byte[] content) {}

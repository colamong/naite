package io.github.colamong.naite.spi;

/**
 * A document of the latest version.
 *
 * @param id number that is never reused within the bundle
 * @param size bytes before compression
 * @param storedSize bytes after compression
 */
public record HeadDoc(int id, String key, byte[] hash, int size, int storedSize) {}

package io.github.colamong.naite.spi;

/**
 * A document of the latest version.
 *
 * @param id number that is not used again, except by a repair, whose keyframe separates the two uses
 * @param size bytes before compression
 * @param storedSize bytes after compression
 */
public record HeadDoc(int id, String key, byte[] hash, int size, int storedSize) {}

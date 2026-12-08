package me.customdisc;

/** A resolved piece of audio. {@code id} is the cache key (12 hex chars). */
public record Track(String id, String url, String title, String uploader, long duration) {
}

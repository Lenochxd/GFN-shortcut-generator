package com.gfnshortcuts;

/** A single game entry from the public GeForce NOW list. */
public class Game {
    public final long cmsId;
    public final String title;
    public final String store;
    public String uuid; // resolved from the catalog (may be null until signed in)

    public Game(long cmsId, String title, String store) {
        this.cmsId = cmsId;
        this.title = title == null ? "" : title;
        this.store = store == null ? "" : store;
    }

    public String label() {
        if (store == null || store.isEmpty()) return title;
        return title + "  (" + store + ")";
    }
}

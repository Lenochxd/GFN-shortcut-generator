package com.gfnshortcuts;

/** A single game entry from the GeForce NOW catalog (one entry per store variant). */
public class Game {
    public final long cmsId;
    public final String title;
    public final String store;
    public String uuid;      // parent app id used by the deep link (may be null)
    public String storeCode; // app-store code for the deep link's store param (e.g. "STEAM")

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

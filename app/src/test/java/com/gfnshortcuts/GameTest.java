package com.gfnshortcuts;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class GameTest {

    @Test
    public void labelIncludesStoreWhenPresent() {
        Game g = new Game(100005111L, "Brawlhalla", "Steam");
        assertEquals("Brawlhalla  (Steam)", g.label());
    }

    @Test
    public void labelOmitsStoreWhenEmpty() {
        Game g = new Game(42L, "Some Game", "");
        assertEquals("Some Game", g.label());
    }
}

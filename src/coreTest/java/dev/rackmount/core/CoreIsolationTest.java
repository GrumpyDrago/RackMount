package dev.rackmount.core;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** Guards CLAUDE.md rule 3: Minecraft and NeoForge must not be reachable from core. */
class CoreIsolationTest {

    @Test
    void minecraftIsNotOnTheClasspath() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("net.minecraft.world.level.Level"));
    }

    @Test
    void neoForgeIsNotOnTheClasspath() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("net.neoforged.fml.common.Mod"));
    }
}

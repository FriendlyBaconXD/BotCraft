package dev.botcraft.platform;

/** Installs the Minecraft 1.21.1 platform implementation. */
public final class PlatformBootstrap {
    private PlatformBootstrap() {
    }

    public static void install() {
        Platform.install(new PlatformImpl1211());
    }
}

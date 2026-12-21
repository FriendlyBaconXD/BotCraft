package dev.botcraft.platform;

/** Installs the Minecraft 26.4.1 platform implementation. */
public final class PlatformBootstrap {
    private PlatformBootstrap() {
    }

    public static void install() {
        Platform.install(new PlatformImpl2641());
    }
}

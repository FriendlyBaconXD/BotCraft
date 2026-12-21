package dev.botcraft.util;

import com.google.gson.JsonParser;
import dev.botcraft.BotCraft;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fetches skin texture properties for a Minecraft username from Mojang's APIs
 * (username -> UUID -> signed/unsigned texture property). Results are cached
 * in memory; fetching happens on a daemon thread so spawning never stalls the
 * server tick. Any failure (offline, invalid name, rate limit) simply means
 * the bot keeps the default skin.
 */
public final class SkinService {
    private SkinService() {
    }

    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();
    private static final Set<String> FETCHING = ConcurrentHashMap.newKeySet();
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /** Cached texture property value (base64) for a username, if already fetched. */
    public static Optional<String> textureValueFor(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(CACHE.get(username.trim().toLowerCase()));
    }

    /** Kicks off background fetches for any usernames not yet cached. */
    public static void prefetch(Collection<String> usernames) {
        if (usernames == null) {
            return;
        }
        for (String username : usernames) {
            if (username == null || username.isBlank()) {
                continue;
            }
            String key = username.trim().toLowerCase();
            if (CACHE.containsKey(key) || !FETCHING.add(key)) {
                continue;
            }
            Thread t = new Thread(() -> {
                try {
                    fetchTextureValue(username.trim()).ifPresent(v -> CACHE.put(key, v));
                } catch (Exception e) {
                    BotCraft.LOGGER.warn("[BotCraft] skin fetch for '{}' failed: {}", username, e.getMessage());
                } finally {
                    FETCHING.remove(key);
                }
            }, "botcraft-skin-" + key);
            t.setDaemon(true);
            t.start();
        }
    }

    /** Blocking fetch (used by the background thread and by unit-style checks). */
    public static Optional<String> fetchTextureValue(String username) throws Exception {
        String profileJson = get("https://api.mojang.com/users/profiles/minecraft/" + username);
        if (profileJson == null) {
            return Optional.empty();
        }
        String id = JsonParser.parseString(profileJson).getAsJsonObject().get("id").getAsString();
        String sessionJson = get("https://sessionserver.mojang.com/session/minecraft/profile/" + id + "?unsigned=true");
        if (sessionJson == null) {
            return Optional.empty();
        }
        var properties = JsonParser.parseString(sessionJson).getAsJsonObject().getAsJsonArray("properties");
        if (properties == null || properties.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(properties.get(0).getAsJsonObject().get("value").getAsString());
    }

    private static String get(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(6))
                .header("User-Agent", "BotCraft/1.0")
                .GET()
                .build();
        HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            return null;
        }
        return response.body();
    }
}

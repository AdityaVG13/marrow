package com.bloodshaders.paper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Bloodstream Paper companion (server-side only).
 *
 * <p>Paper is a server platform with no GPU rendering pipeline. This plugin cannot
 * load, compile, or run shaders, and it never tries to. Its only client-facing job
 * is to recommend a Bloodstream shaderpack and quality profile over the plugin
 * messaging channel {@code bloodstream:recommend}. Clients that run the Bloodstream
 * mod (NeoForge, Fabric/Quilt, or Forge) can act on the recommendation; the actual
 * rendering happens on each client.</p>
 */
public final class BloodstreamPaperPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    /** Plugin messaging channel used to advertise the recommendation. */
    public static final String CHANNEL = "bloodstream:recommend";

    /** Payload schema version. */
    public static final int PAYLOAD_SCHEMA = 1;

    /** Hard limit from the Minecraft plugin messaging protocol. */
    public static final int MAX_PAYLOAD_BYTES = 32000;

    private static final String LOG_PREFIX = "[Bloodstream] ";
    private static final String SERVER_SIDE_ONLY_NOTE =
            "Paper is server-side only and has no GPU rendering: it cannot load shaders. "
            + "Shaders run on each client through the Bloodstream mod (NeoForge, Fabric/Quilt, or Forge).";

    private static final Pattern PACK_ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");

    /** Canonical profile names, indexed by profile id 0..4. */
    private static final String[] PROFILE_NAMES = { "flash", "pulse", "artery", "crimson", "overdrive" };

    /** Short, honest descriptions of each Bloodstream quality profile. */
    private static final String[] PROFILE_DESCRIPTIONS = {
        "1-pass forward final only; lowest GPU cost",
        "default; zero duplicate shadow pass, balanced quality",
        "richer clouds, SSR, godrays, and sharpening",
        "long-range SSCS, volumetric clouds, full SSR, FXAA + CAS",
        "desktop/RTX maximum quality"
    };

    /** Profile aliases accepted by commands and config. */
    private static final Map<String, Integer> PROFILE_ALIASES = Map.of(
            "flash", 0,
            "turbo", 0,
            "pulse", 1,
            "zerocost", 1,
            "artery", 2,
            "air60", 2,
            "crimson", 3,
            "faithful", 3,
            "overdrive", 4
    );

    /** Ranked Bloodstream pack catalog (rank 1..30) as id -> display name. */
    private static final Map<String, String> PACK_CATALOG = buildCatalog();

    private volatile Recommendation recommendation;
    private boolean channelRegistered;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        if (!getServer().getMessenger().isOutgoingChannelRegistered(this, CHANNEL)) {
            getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        }
        channelRegistered = true;

        getServer().getPluginManager().registerEvents(this, this);

        PluginCommand command = getCommand("bloodstream");
        if (command == null) {
            getLogger().severe(LOG_PREFIX + "Command 'bloodstream' is missing from plugin.yml; disabling.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        command.setExecutor(this);
        command.setTabCompleter(this);

        boolean valid = loadRecommendation();
        Recommendation rec = recommendation;
        String summary;
        if (rec != null) {
            summary = "pack '" + rec.packId() + "' (" + rec.packName() + "), profile '" + rec.profileName()
                    + "' (" + rec.profileIndex() + ")";
        } else if (!valid) {
            summary = "none (invalid configuration; check config.yml)";
        } else {
            summary = "none";
        }
        getLogger().info(LOG_PREFIX + "BloodstreamPaper " + getPluginMeta().getVersion()
                + " enabled. Server-side only: Paper does not render shaders; shaders run on the client. "
                + "Channel " + CHANNEL + "; recommended " + summary + ".");
    }

    @Override
    public void onDisable() {
        if (channelRegistered) {
            try {
                getServer().getMessenger().unregisterOutgoingPluginChannel(this, CHANNEL);
            } catch (Throwable t) {
                getLogger().warning(LOG_PREFIX + "Could not unregister channel " + CHANNEL + ": " + t.getMessage());
            }
            channelRegistered = false;
        }
        getServer().getScheduler().cancelTasks(this);
        getLogger().info(LOG_PREFIX + "BloodstreamPaper disabled.");
    }

    // ------------------------------------------------------------------
    // Recommendation state
    // ------------------------------------------------------------------

    /**
     * Reads the recommendation from config and rebuilds the payload.
     *
     * @return true when the config is valid (including "none"); false when a value
     *         was rejected and the recommendation was cleared
     */
    private boolean loadRecommendation() {
        boolean valid = true;
        String packRaw = getConfig().getString("recommend.pack", "");
        String pack = packRaw == null ? "" : packRaw.trim().toLowerCase(Locale.ROOT);

        if (pack.isEmpty() || pack.equals("none") || pack.equals("off")) {
            recommendation = null;
            return true;
        }
        if (!PACK_ID.matcher(pack).matches()) {
            getLogger().warning(LOG_PREFIX + "Invalid recommend.pack '" + packRaw
                    + "' (expected [a-z0-9][a-z0-9_-]{0,63}); no pack will be recommended.");
            recommendation = null;
            return false;
        }

        String profileRaw = getConfig().getString("recommend.profile", "pulse");
        String profileName = profileRaw == null ? "" : profileRaw.trim().toLowerCase(Locale.ROOT);
        Integer profileIndex = PROFILE_ALIASES.get(profileName);
        if (profileIndex == null) {
            getLogger().warning(LOG_PREFIX + "Invalid recommend.profile '" + profileRaw
                    + "' (expected flash|pulse|artery|crimson|overdrive); falling back to 'pulse'.");
            profileIndex = 1;
            valid = false;
        }
        String canonicalProfile = PROFILE_NAMES[profileIndex];

        String nameRaw = getConfig().getString("recommend.name", "");
        String name = nameRaw == null ? "" : nameRaw.trim();
        if (name.isEmpty()) {
            name = PACK_CATALOG.getOrDefault(pack, pack);
        } else if (name.length() > 96) {
            name = name.substring(0, 96);
        }

        String urlRaw = getConfig().getString("recommend.url", "");
        String url = urlRaw == null ? "" : urlRaw.trim();
        if (!url.isEmpty() && !isValidUrl(url)) {
            getLogger().warning(LOG_PREFIX + "Invalid recommend.url (expected http:// or https://); ignoring it.");
            url = "";
            valid = false;
        }

        String shaRaw = getConfig().getString("recommend.sha256", "");
        String sha = shaRaw == null ? "" : shaRaw.trim().toLowerCase(Locale.ROOT);
        if (!sha.isEmpty() && !SHA256.matcher(sha).matches()) {
            getLogger().warning(LOG_PREFIX + "Invalid recommend.sha256 (expected 64 hex characters); ignoring it.");
            sha = "";
            valid = false;
        }

        try {
            String json = buildPayloadJson(pack, name, canonicalProfile, profileIndex, url, sha);
            byte[] payload = json.getBytes(StandardCharsets.UTF_8);
            if (payload.length >= MAX_PAYLOAD_BYTES) {
                getLogger().warning(LOG_PREFIX + "Recommendation payload is too large (" + payload.length
                        + " bytes); no pack will be recommended.");
                recommendation = null;
                return false;
            }
            recommendation = new Recommendation(pack, name, canonicalProfile, profileIndex, url, sha, payload, json);
        } catch (Throwable t) {
            getLogger().warning(LOG_PREFIX + "Could not build recommendation payload: " + t.getMessage());
            recommendation = null;
            return false;
        }
        return valid;
    }

    private static String buildPayloadJson(String pack, String name, String profile, int profileIndex,
            String url, String sha256) {
        StringBuilder sb = new StringBuilder(384);
        sb.append('{');
        field(sb, "schema", String.valueOf(PAYLOAD_SCHEMA)).append(',');
        field(sb, "type", jsonString("recommend_pack")).append(',');
        field(sb, "pack", jsonString(pack)).append(',');
        field(sb, "name", jsonString(name)).append(',');
        field(sb, "profile", jsonString(profile)).append(',');
        sb.append("\"profile_id\":").append(profileIndex).append(',');
        field(sb, "url", jsonString(url)).append(',');
        field(sb, "sha256", jsonString(sha256)).append(',');
        sb.append("\"server_side_only\":true").append(',');
        field(sb, "message", jsonString(SERVER_SIDE_ONLY_NOTE));
        sb.append('}');
        return sb.toString();
    }

    private static StringBuilder field(StringBuilder sb, String key, String rawJsonValue) {
        return sb.append('"').append(key).append("\":").append(rawJsonValue);
    }

    private static String jsonString(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 16);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static boolean isValidUrl(String url) {
        if (url.length() > 1024) {
            return false;
        }
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            return scheme != null
                    && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                    && uri.getHost() != null && !uri.getHost().isEmpty();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Delivery
    // ------------------------------------------------------------------

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Recommendation rec = recommendation;
        if (rec == null || !getConfig().getBoolean("advertise-on-join", true)) {
            return;
        }
        Player player = event.getPlayer();
        int delay = Math.max(0, getConfig().getInt("advertise-delay-ticks", 20));
        if (delay == 0) {
            deliver(player);
            return;
        }
        try {
            player.getScheduler().runDelayed(this, task -> deliver(player), null, delay);
        } catch (Throwable t) {
            getLogger().warning(LOG_PREFIX + "Could not schedule recommendation for " + player.getName()
                    + ": " + t.getMessage());
        }
    }

    /** Sends the current recommendation to one player. Returns true when it was handed to the player. */
    private boolean deliver(Player player) {
        Recommendation rec = recommendation;
        if (rec == null || !player.isOnline()) {
            return false;
        }
        try {
            player.sendPluginMessage(this, CHANNEL, rec.payload().clone());
            return true;
        } catch (Throwable t) {
            getLogger().warning(LOG_PREFIX + "Could not send recommendation to " + player.getName()
                    + ": " + t.getMessage());
            return false;
        }
    }

    private int broadcast() {
        int sent = 0;
        for (Player player : getServer().getOnlinePlayers()) {
            if (deliver(player)) {
                sent++;
            }
        }
        return sent;
    }

    // ------------------------------------------------------------------
    // Command: /bloodstream [info|set <pack> [profile]|reload]
    // ------------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("info")) {
            return handleInfo(sender, label);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "set":
                return handleSet(sender, label, args);
            case "reload":
                return handleReload(sender, label);
            default:
                usage(sender, label);
                return true;
        }
    }

    private boolean handleInfo(CommandSender sender, String label) {
        if (!sender.hasPermission("bloodstream.info")) {
            sender.sendMessage(Component.text("You do not have permission to view the Bloodstream recommendation.",
                    NamedTextColor.RED));
            return true;
        }
        Recommendation rec = recommendation;
        sender.sendMessage(Component.text("Bloodstream recommendation (server-side only)", NamedTextColor.GOLD));
        if (rec == null) {
            sender.sendMessage(Component.text("Recommended pack: none", NamedTextColor.GRAY));
        } else {
            sender.sendMessage(Component.text()
                    .append(Component.text("Recommended pack: ", NamedTextColor.GRAY))
                    .append(Component.text(rec.packName(), NamedTextColor.WHITE))
                    .append(Component.text(" (" + rec.packId() + ")", NamedTextColor.DARK_GRAY))
                    .build());
            sender.sendMessage(Component.text()
                    .append(Component.text("Profile: ", NamedTextColor.GRAY))
                    .append(Component.text(rec.profileName(), NamedTextColor.WHITE))
                    .append(Component.text(" [" + rec.profileIndex() + "] - "
                            + PROFILE_DESCRIPTIONS[rec.profileIndex()], NamedTextColor.DARK_GRAY))
                    .build());
        }
        sender.sendMessage(Component.text()
                .append(Component.text("Channel: ", NamedTextColor.GRAY))
                .append(Component.text(CHANNEL, NamedTextColor.WHITE))
                .append(Component.text(" (join advertisement "
                        + (getConfig().getBoolean("advertise-on-join", true) ? "on" : "off") + ")",
                        NamedTextColor.DARK_GRAY))
                .build());
        sender.sendMessage(Component.text(SERVER_SIDE_ONLY_NOTE, NamedTextColor.YELLOW));
        sender.sendMessage(Component.text("Clients must run the Bloodstream mod and apply the pack on their client.",
                NamedTextColor.GRAY));
        return true;
    }

    private boolean handleSet(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("bloodstream.admin")) {
            sender.sendMessage(Component.text("You do not have permission to change the Bloodstream recommendation.",
                    NamedTextColor.RED));
            return true;
        }
        if (args.length < 2 || args.length > 3) {
            sender.sendMessage(Component.text("Usage: /" + label + " set <pack> [profile]", NamedTextColor.RED));
            return true;
        }

        String pack = args[1].trim().toLowerCase(Locale.ROOT);
        if (pack.equals("none") || pack.equals("off")) {
            getConfig().set("recommend.pack", "none");
            saveConfig();
            recommendation = null;
            getLogger().info(LOG_PREFIX + "Cleared the recommended pack.");
            sender.sendMessage(Component.text("Bloodstream: no pack is recommended now (set to none).",
                    NamedTextColor.GREEN));
            return true;
        }
        if (!PACK_ID.matcher(pack).matches()) {
            sender.sendMessage(Component.text("Invalid pack id '" + args[1]
                    + "'. Expected [a-z0-9][a-z0-9_-]{0,63} or 'none'.", NamedTextColor.RED));
            return true;
        }

        String profile;
        if (args.length == 3) {
            String profileRaw = args[2].trim().toLowerCase(Locale.ROOT);
            Integer resolved = PROFILE_ALIASES.get(profileRaw);
            if (resolved == null) {
                sender.sendMessage(Component.text("Invalid profile '" + args[2]
                        + "'. Use one of: flash, pulse, artery, crimson, overdrive.", NamedTextColor.RED));
                return true;
            }
            profile = PROFILE_NAMES[resolved];
        } else {
            String current = getConfig().getString("recommend.profile", "pulse");
            Integer resolved = current == null ? null : PROFILE_ALIASES.get(current.trim().toLowerCase(Locale.ROOT));
            profile = PROFILE_NAMES[resolved == null ? 1 : resolved];
        }

        getConfig().set("recommend.pack", pack);
        getConfig().set("recommend.profile", profile);
        saveConfig();

        boolean valid = loadRecommendation();
        Recommendation rec = recommendation;
        if (rec == null) {
            sender.sendMessage(Component.text("Could not apply the recommendation; check the server log.",
                    NamedTextColor.RED));
            return true;
        }
        getLogger().info(LOG_PREFIX + "Recommendation changed to pack '" + rec.packId() + "' ("
                + rec.packName() + "), profile '" + rec.profileName() + "' (" + rec.profileIndex()
                + ") by " + sender.getName() + ".");
        sender.sendMessage(Component.text()
                .append(Component.text("Bloodstream recommends ", NamedTextColor.GREEN))
                .append(Component.text(rec.packName(), NamedTextColor.WHITE))
                .append(Component.text(" (" + rec.packId() + ") with profile ", NamedTextColor.GREEN))
                .append(Component.text(rec.profileName(), NamedTextColor.WHITE))
                .append(Component.text(".", NamedTextColor.GREEN))
                .build());
        if (!valid) {
            sender.sendMessage(Component.text("Some config values were invalid and were ignored; check the log.",
                    NamedTextColor.YELLOW));
        }
        if (!PACK_CATALOG.containsKey(rec.packId())) {
            sender.sendMessage(Component.text("Note: '" + rec.packId()
                    + "' is not in the bundled top-30 catalog; it is sent as a custom pack id.",
                    NamedTextColor.YELLOW));
        }
        if (getConfig().getBoolean("broadcast-on-change", true)) {
            int sent = broadcast();
            sender.sendMessage(Component.text("Sent to " + sent + " online player(s) on " + CHANNEL + ".",
                    NamedTextColor.GRAY));
        }
        return true;
    }

    private boolean handleReload(CommandSender sender, String label) {
        if (!sender.hasPermission("bloodstream.admin")) {
            sender.sendMessage(Component.text("You do not have permission to reload the Bloodstream config.",
                    NamedTextColor.RED));
            return true;
        }
        reloadConfig();
        boolean valid = loadRecommendation();
        Recommendation rec = recommendation;
        String summary = rec == null ? "none"
                : rec.packName() + " (" + rec.packId() + "), profile " + rec.profileName()
                        + " (" + rec.profileIndex() + ")";
        getLogger().info(LOG_PREFIX + "Configuration reloaded; now recommending " + summary + ".");
        sender.sendMessage(Component.text("Bloodstream config reloaded. Recommended: " + summary,
                valid ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
        if (!valid) {
            sender.sendMessage(Component.text("Some config values were invalid and were ignored; check the log.",
                    NamedTextColor.YELLOW));
        }
        return true;
    }

    private void usage(CommandSender sender, String label) {
        sender.sendMessage(Component.text("Usage: /" + label + " [info|set <pack> [profile]|reload]",
                NamedTextColor.YELLOW));
        if (sender.hasPermission("bloodstream.admin")) {
            sender.sendMessage(Component.text("Profiles: flash (turbo), pulse (zerocost, default), artery (air60), "
                    + "crimson (faithful), overdrive. Use 'set none' to clear.", NamedTextColor.GRAY));
        }
    }

    // ------------------------------------------------------------------
    // Tab completion
    // ------------------------------------------------------------------

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> options = new ArrayList<>();
            if (sender.hasPermission("bloodstream.info")) {
                options.add("info");
            }
            if (sender.hasPermission("bloodstream.admin")) {
                options.add("set");
                options.add("reload");
            }
            return filterPrefix(options, args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("set")
                && sender.hasPermission("bloodstream.admin")) {
            List<String> options = new ArrayList<>(PACK_CATALOG.keySet());
            options.add("none");
            return filterPrefix(options, args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("set")
                && sender.hasPermission("bloodstream.admin")) {
            return filterPrefix(List.of(PROFILE_NAMES), args[2]);
        }
        return List.of();
    }

    private static List<String> filterPrefix(List<String> options, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        Set<String> result = new TreeSet<>();
        for (String option : options) {
            if (option.startsWith(lower)) {
                result.add(option);
            }
        }
        return new ArrayList<>(result);
    }

    private static Map<String, String> buildCatalog() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("complementary-reimagined", "Complementary Shaders - Reimagined");
        map.put("complementary-unbound", "Complementary Shaders - Unbound");
        map.put("bsl-shaders", "BSL Shaders");
        map.put("photon-shader", "Photon Shaders");
        map.put("solas-shader", "Solas Shader");
        map.put("bliss-shader", "Bliss Shaders");
        map.put("makeup-ultra-fast-shaders", "MakeUp - Ultra Fast");
        map.put("rethinking-voxels", "Rethinking Voxels");
        map.put("mellow", "Mellow");
        map.put("super-duper-vanilla", "Super Duper Vanilla");
        map.put("insanity-shader", "Insanity Shader");
        map.put("astralex", "AstraLex Shaders");
        map.put("miniature-shader", "Miniature Shader");
        map.put("pastel-shaders", "Pastel Shaders");
        map.put("nostalgia-shader", "Nostalgia Shader");
        map.put("hysteria-shaders", "Hysteria Shaders");
        map.put("potato-shaders", "Potato Shaders");
        map.put("kappa-shader", "Kappa Shader");
        map.put("spooklementary", "Spooklementary");
        map.put("vanillaa", "VanillAA");
        map.put("i-like-vanilla", "I Like Vanilla");
        map.put("vanilla-plus-shader", "Vanilla Plus Shader");
        map.put("visual-vibrance", "Visual Vibrance");
        map.put("noble", "Noble Shaders");
        map.put("bsl-shaders-classic", "BSL Shaders - Classic");
        map.put("shrimple", "Shrimple");
        map.put("bloop-shaders", "Bloop Shaders");
        map.put("fastpbr", "FastPBR");
        map.put("lite-shaders", "E-LITE shaders (MakeUp edit)");
        map.put("clarityshader", "Clarity");
        return java.util.Collections.unmodifiableMap(map);
    }

    /** Immutable recommendation plus its pre-serialized payload. */
    private record Recommendation(
            String packId,
            String packName,
            String profileName,
            int profileIndex,
            String url,
            String sha256,
            byte[] payload,
            String json) {
    }
}

package com.bloodstream.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Loads the 32-slot {@code atlas.json} emitted by {@code bloodstream compile-atlas}
 * into {@link PackEntry} instances. Parsing is deliberately tolerant: palette and
 * optics may be JSON objects keyed by canonical names, JSON arrays of floats,
 * hex strings, or {@code [r,g,b]} triples. Missing slots are filled with
 * deterministic placeholders and slot 0 is always the vanilla passthrough.
 */
public final class AtlasLoader {
    private AtlasLoader() {}

    public static PackEntry[] load(Path atlasJson) throws IOException {
        if (atlasJson == null) throw new IOException("atlas.json path is null");
        try (InputStream in = Files.newInputStream(atlasJson)) {
            return load(in);
        }
    }

    public static PackEntry[] loadOrDefault(Path atlasJson) {
        try {
            if (atlasJson != null && Files.isRegularFile(atlasJson)) return load(atlasJson);
        } catch (Exception ignored) {
            // fall through to defaults
        }
        return defaultPacks();
    }

    public static PackEntry[] load(InputStream in) throws IOException {
        if (in == null) throw new IOException("atlas.json stream is null");
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(reader);
            return parse(root);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Invalid atlas.json: " + e.getMessage(), e);
        }
    }

    public static PackEntry[] loadString(String json) throws IOException {
        if (json == null) throw new IOException("atlas.json content is null");
        try {
            return parse(JsonParser.parseString(json));
        } catch (Exception e) {
            throw new IOException("Invalid atlas.json: " + e.getMessage(), e);
        }
    }

    public static PackEntry[] defaultPacks() {
        PackEntry[] out = new PackEntry[PackEntry.SLOTS];
        for (int i = 0; i < out.length; i++) out[i] = PackEntry.placeholder(i);
        out[0] = PackEntry.vanilla();
        return out;
    }

    public static PackEntry[] parse(JsonElement root) {
        PackEntry[] out = new PackEntry[PackEntry.SLOTS];
        boolean[] seen = new boolean[PackEntry.SLOTS];
        List<JsonObject> items = new ArrayList<>();

        if (root == null) {
            return defaultPacks();
        }
        if (root.isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray()) {
                if (el != null && el.isJsonObject()) items.add(el.getAsJsonObject());
            }
        } else if (root.isJsonObject()) {
            JsonObject obj = root.getAsJsonObject();
            JsonElement arr = firstPresent(obj, "packs", "slots", "entries");
            if (arr != null && arr.isJsonArray()) {
                for (JsonElement el : arr.getAsJsonArray()) {
                    if (el != null && el.isJsonObject()) items.add(el.getAsJsonObject());
                }
            } else if (firstPresent(obj, "id", "slug", "rank", "slot", "name") != null) {
                items.add(obj);
            } else {
                // Object keyed by slot number or slug.
                for (Map.Entry<String, JsonElement> en : obj.entrySet()) {
                    if (en.getValue() != null && en.getValue().isJsonObject()) {
                        JsonObject o = en.getValue().getAsJsonObject();
                        if (firstPresent(o, "rank", "slot", "index") == null) {
                            try {
                                JsonObject copy = o.deepCopy();
                                copy.addProperty("rank", Integer.parseInt(en.getKey().trim()));
                                items.add(copy);
                            } catch (NumberFormatException ignored) {
                                items.add(o);
                            }
                        } else {
                            items.add(o);
                        }
                    }
                }
            }
        }
        if (items.isEmpty()) return defaultPacks();

        for (int order = 0; order < items.size(); order++) {
            JsonObject item = items.get(order);
            int rank = intOf(firstPresent(item, "rank", "slot", "index"), order);
            rank = PackEntry.clampRank(rank);
            PackEntry e = PackEntry.placeholder(rank);

            String id = stringOf(firstPresent(item, "id", "slug", "pack_id"), null);
            String name = stringOf(firstPresent(item, "name", "display_name", "title"), null);
            if (id != null && !id.isBlank()) e.id = id.trim();
            if (name != null && !name.isBlank()) e.name = name.trim();
            String inspired = stringOf(firstPresent(item, "inspired_by", "inspiredBy", "inspired"), null);
            if (inspired != null) e.inspiredBy = inspired;
            String tagline = stringOf(firstPresent(item, "tagline", "description", "subtitle"), null);
            if (tagline != null) e.tagline = tagline;
            String category = stringOf(firstPresent(item, "category", "cat"), null);
            if (category != null) e.category = category;
            JsonElement vanillaEl = firstPresent(item, "is_vanilla", "isVanilla", "vanilla");
            if (vanillaEl != null && vanillaEl.isJsonPrimitive() && vanillaEl.getAsJsonPrimitive().isBoolean()) {
                e.isVanilla = vanillaEl.getAsBoolean();
            }
            if (rank == 0) e.isVanilla = true;
            if (e.isVanilla && rank != 0) {
                System.arraycopy(PackEntry.vanillaV3(), 0, e.v3, 0, PackEntry.V3_FLOATS);
            }
            e.sourceBytes = Math.max(0, intOf(firstPresent(item, "source_bytes", "sourceBytes", "bytes", "size"), 0));

            JsonElement palEl = firstPresent(item, "palette", "colors", "pal");
            if (palEl != null) {
                parsePalette(palEl, e.palette);
            } else {
                // Flattened "palette_<key>" or raw canonical keys at item level.
                JsonObject flat = new JsonObject();
                for (String key : PackEntry.PALETTE_KEYS) {
                    JsonElement v = firstPresent(item, key, "palette_" + key, "pal_" + key);
                    if (v != null) flat.add(key, v);
                }
                if (flat.size() > 0) parsePalette(flat, e.palette);
            }

            JsonElement optEl = firstPresent(item, "optics", "params", "opt");
            if (optEl != null) {
                parseOptics(optEl, e.optics);
            } else {
                JsonObject flat = new JsonObject();
                for (String key : PackEntry.OPTICS_KEYS) {
                    JsonElement v = firstPresent(item, key, "optics_" + key, "opt_" + key);
                    if (v != null) flat.add(key, v);
                }
                if (flat.size() > 0) parseOptics(flat, e.optics);
            }

            JsonElement v3El = item.get("v3");
            if (v3El != null && v3El.isJsonArray()) {
                JsonArray arr = v3El.getAsJsonArray();
                int n = Math.min(arr.size(), PackEntry.V3_FLOATS);
                for (int i = 0; i < n; i++) {
                    e.v3[i] = finite(floatOf(arr.get(i), e.v3[i]));
                }
            }

            out[rank] = e;
            seen[rank] = true;
        }

        for (int i = 0; i < PackEntry.SLOTS; i++) {
            if (!seen[i]) out[i] = PackEntry.placeholder(i);
        }
        if (!seen[0]) out[0] = PackEntry.vanilla();
        out[0].rank = 0;
        out[0].isVanilla = true;
        if (out[0].id == null || out[0].id.isBlank()) out[0].id = "vanilla";
        if (out[0].name == null || out[0].name.isBlank()) out[0].name = "Vanilla";
        return out;
    }

    private static void parsePalette(JsonElement el, float[] palette) {
        if (el == null || el.isJsonNull()) return;
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() == PackEntry.PALETTE_FLOATS) {
                for (int i = 0; i < PackEntry.PALETTE_FLOATS; i++) {
                    palette[i] = clamp01(floatOf(arr.get(i), palette[i]));
                }
                return;
            }
            if (arr.size() == PackEntry.PALETTE_COLORS) {
                for (int c = 0; c < PackEntry.PALETTE_COLORS && c < arr.size(); c++) {
                    putColor(palette, c, parseColor(arr.get(c), palette, c));
                }
                return;
            }
            // Possibly array of 34 hex strings or array of triples.
            for (int c = 0; c < PackEntry.PALETTE_COLORS && c < arr.size(); c++) {
                JsonElement ce = arr.get(c);
                if (ce != null && (ce.isJsonArray() || ce.isJsonPrimitive())) {
                    putColor(palette, c, parseColor(ce, palette, c));
                }
            }
            return;
        }
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            JsonElement nested = firstPresent(obj, "colors", "values", "palette");
            if (nested != null && nested != el && (nested.isJsonArray() || nested.isJsonObject())) {
                if (nested.isJsonArray()) {
                    parsePalette(nested, palette);
                    return;
                }
            }
            for (int c = 0; c < PackEntry.PALETTE_COLORS; c++) {
                String key = PackEntry.PALETTE_KEYS[c];
                JsonElement v = obj.get(key);
                if (v == null) {
                    // tolerate keys without underscores or with dashes
                    v = obj.get(key.replace('_', '-'));
                }
                if (v == null) continue;
                putColor(palette, c, parseColor(v, palette, c));
            }
        }
    }

    private static void putColor(float[] palette, int colorIdx, float[] rgb) {
        int i = colorIdx * 3;
        palette[i] = clamp01(rgb[0]);
        palette[i + 1] = clamp01(rgb[1]);
        palette[i + 2] = clamp01(rgb[2]);
    }

    private static float[] parseColor(JsonElement el, float[] palette, int colorIdx) {
        float[] def = {palette[colorIdx * 3], palette[colorIdx * 3 + 1], palette[colorIdx * 3 + 2]};
        if (el == null || el.isJsonNull()) return def;
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isString()) {
                String s = p.getAsString().trim();
                if (s.startsWith("#")) return parseHexColor(s, def);
                if (s.contains(",")) {
                    String[] parts = s.split(",");
                    if (parts.length >= 3) {
                        float r = parseChannel(parts[0]);
                        float g = parseChannel(parts[1]);
                        float b = parseChannel(parts[2]);
                        return new float[]{r, g, b};
                    }
                }
                try {
                    float v = Float.parseFloat(s);
                    return new float[]{clamp01(v), clamp01(v), clamp01(v)};
                } catch (NumberFormatException ignored) {
                    return def;
                }
            }
            if (p.isNumber()) {
                float v = p.getAsFloat();
                return new float[]{clamp01(v), clamp01(v), clamp01(v)};
            }
            return def;
        }
        if (el.isJsonArray()) {
            JsonArray a = el.getAsJsonArray();
            if (a.size() >= 3) {
                float r = numChannel(a.get(0));
                float g = numChannel(a.get(1));
                float b = numChannel(a.get(2));
                return new float[]{clamp01(r), clamp01(g), clamp01(b)};
            }
            if (a.size() == 1) {
                float v = numChannel(a.get(0));
                return new float[]{clamp01(v), clamp01(v), clamp01(v)};
            }
            return def;
        }
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            if (o.has("hex")) return parseColor(o.get("hex"), palette, colorIdx);
            if (o.has("r") || o.has("g") || o.has("b")) {
                return new float[]{
                        clamp01(floatOf(o.get("r"), def[0])),
                        clamp01(floatOf(o.get("g"), def[1])),
                        clamp01(floatOf(o.get("b"), def[2]))
                };
            }
        }
        return def;
    }

    private static float numChannel(JsonElement el) {
        if (el == null || el.isJsonNull()) return 0f;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return parseChannel(el.getAsString());
        }
        float v = floatOf(el, 0f);
        return v > 1.0f && v <= 255.0f ? v / 255f : v;
    }

    private static float parseChannel(String s) {
        String t = s.trim();
        float v;
        try {
            v = Float.parseFloat(t);
        } catch (NumberFormatException e) {
            return 0f;
        }
        return v > 1.0f && v <= 255.0f ? v / 255f : v;
    }

    /** Parses #RGB, #RRGGBB or #RRGGBBAA into sRGB 0..1. */
    public static float[] parseHexColor(String hex, float[] fallback) {
        if (hex == null) return fallback;
        String s = hex.trim();
        if (s.startsWith("#")) s = s.substring(1);
        try {
            if (s.length() == 3) {
                int r = Integer.parseInt(s.substring(0, 1), 16) * 17;
                int g = Integer.parseInt(s.substring(1, 2), 16) * 17;
                int b = Integer.parseInt(s.substring(2, 3), 16) * 17;
                return new float[]{r / 255f, g / 255f, b / 255f};
            }
            if (s.length() == 6 || s.length() == 8) {
                int r = Integer.parseInt(s.substring(0, 2), 16);
                int g = Integer.parseInt(s.substring(2, 4), 16);
                int b = Integer.parseInt(s.substring(4, 6), 16);
                return new float[]{r / 255f, g / 255f, b / 255f};
            }
        } catch (NumberFormatException ignored) {
            // fall through
        }
        return fallback;
    }

    private static void parseOptics(JsonElement el, float[] optics) {
        if (el == null || el.isJsonNull()) return;
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            int n = Math.min(arr.size(), PackEntry.OPTICS_FLOATS);
            for (int i = 0; i < n; i++) optics[i] = finite(floatOf(arr.get(i), optics[i]));
            return;
        }
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            JsonElement nested = firstPresent(obj, "values", "optics", "params");
            if (nested != null && nested.isJsonArray()) {
                parseOptics(nested, optics);
                return;
            }
            for (int i = 0; i < PackEntry.OPTICS_FLOATS; i++) {
                String key = PackEntry.OPTICS_KEYS[i];
                JsonElement v = obj.get(key);
                if (v == null) v = obj.get(key.replace('_', '-'));
                if (v == null) continue;
                if (key.equals("cloud_style")) {
                    optics[i] = parseCloudStyle(v, optics[i]);
                } else if (key.equals("tonemap")) {
                    optics[i] = parseTonemap(v, optics[i]);
                } else {
                    optics[i] = finite(floatOf(v, optics[i]));
                }
            }
        }
    }

    private static float parseCloudStyle(JsonElement v, float def) {
        if (v == null || v.isJsonNull()) return def;
        if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) {
            String s = v.getAsString().trim().toLowerCase(Locale.ROOT);
            for (int i = 0; i < PackEntry.CLOUD_STYLE_OPTIC_NAMES.length; i++) {
                if (PackEntry.CLOUD_STYLE_OPTIC_NAMES[i].equals(s)) return i;
            }
            return def;
        }
        return Math.max(0f, Math.min(4f, Math.round(floatOf(v, def))));
    }

    private static float parseTonemap(JsonElement v, float def) {
        if (v == null || v.isJsonNull()) return def;
        if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) {
            String s = v.getAsString().trim().toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
            if (s.equals("uncharted2") || s.equals("uncharted")) return 5;
            if (s.equals("filmic")) return 4;
            if (s.equals("agx")) return 3;
            if (s.equals("aces")) return 2;
            if (s.equals("reinhard")) return 1;
            if (s.equals("vanilla") || s.equals("none") || s.equals("pack")) return 0;
            return def;
        }
        return Math.max(0f, Math.min(5f, Math.round(floatOf(v, def))));
    }

    private static JsonElement firstPresent(JsonObject obj, String... keys) {
        if (obj == null) return null;
        for (String k : keys) {
            if (obj.has(k)) {
                JsonElement e = obj.get(k);
                if (e != null && !e.isJsonNull()) return e;
            }
        }
        return null;
    }

    private static String stringOf(JsonElement e, String def) {
        if (e == null || e.isJsonNull()) return def;
        if (e.isJsonPrimitive()) {
            try {
                return e.getAsString();
            } catch (Exception ignored) {
                return def;
            }
        }
        return def;
    }

    private static int intOf(JsonElement e, int def) {
        if (e == null || e.isJsonNull()) return def;
        if (e.isJsonPrimitive()) {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isNumber()) {
                try {
                    return p.getAsInt();
                } catch (Exception ignored) {
                    return def;
                }
            }
            if (p.isString()) {
                try {
                    return (int) Math.round(Double.parseDouble(p.getAsString().trim()));
                } catch (Exception ignored) {
                    return def;
                }
            }
        }
        return def;
    }

    private static float floatOf(JsonElement e, float def) {
        if (e == null || e.isJsonNull()) return def;
        if (e.isJsonPrimitive()) {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isNumber()) {
                try {
                    return finite(p.getAsFloat());
                } catch (Exception ignored) {
                    return def;
                }
            }
            if (p.isString()) {
                try {
                    return finite(Float.parseFloat(p.getAsString().trim()));
                } catch (Exception ignored) {
                    return def;
                }
            }
        }
        return def;
    }

    private static float finite(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) return 0f;
        return Math.max(0f, Math.min(1f, v));
    }
}

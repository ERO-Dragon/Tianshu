package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The release's byte-level BPE tokenizer, read from {@code tokenizer.json}.
 *
 * <p>The graph does not consume text: it consumes ids, and they must be the same ids the reference produced, including
 * the BOS/EOS the post-processor inserts. Reproducing that means honouring the file rather than this class: the split
 * pattern, the byte-level alphabet, the merge ranks and the special-token template all come from the JSON, so a
 * re-released tokenizer is picked up without touching code.</p>
 */
public final class Zonos3Tokenizer {
    private final Map<String, Integer> vocabulary = new LinkedHashMap<>();
    private final Map<String, Integer> ranks = new HashMap<>();
    /** Byte value to the printable character byte-level BPE represents it with. */
    private final char[] byteToChar = new char[256];
    private final Map<String, Integer> addedTokens = new HashMap<>();
    private final List<Integer> prefix = new ArrayList<>();
    private final List<Integer> suffix = new ArrayList<>();
    private Pattern splitPattern;
    private int unknownId;

    private Zonos3Tokenizer() {
    }

    public static Zonos3Tokenizer load(Path tokenizerJson) throws IOException {
        if (!Files.isRegularFile(tokenizerJson)) {
            throw new IOException("tokenizer.json is missing: " + tokenizerJson);
        }
        Zonos3Tokenizer tokenizer = new Zonos3Tokenizer();
        try (Reader reader = Files.newBufferedReader(tokenizerJson, StandardCharsets.UTF_8)) {
            tokenizer.read(com.google.gson.JsonParser.parseReader(reader).getAsJsonObject());
        }
        tokenizer.validate();
        return tokenizer;
    }

    public int bosId() {
        return prefix.isEmpty() ? unknownId : prefix.get(0);
    }

    public int eosId() {
        return suffix.isEmpty() ? unknownId : suffix.get(suffix.size() - 1);
    }

    /** @return BOS, the text's ids, EOS - exactly what the reference tokenizer returns for one sequence */
    public int[] encode(String text) {
        List<Integer> ids = new ArrayList<>(prefix);
        ids.addAll(encodeBody(text == null ? "" : text));
        ids.addAll(suffix);
        return ids.stream().mapToInt(Integer::intValue).toArray();
    }

    private List<Integer> encodeBody(String text) {
        List<Integer> ids = new ArrayList<>();
        for (String piece : split(text)) {
            Integer added = addedTokens.get(piece);
            if (added != null) {
                ids.add(added);
                continue;
            }
            ids.addAll(byteLevelBpe(piece));
        }
        return ids;
    }

    /**
     * Applies the file's split pattern with {@code Isolated} behaviour: every match becomes its own piece and the text
     * between matches stays in order.
     */
    private List<String> split(String text) {
        List<String> pieces = new ArrayList<>();
        if (splitPattern == null) {
            pieces.add(text);
            return pieces;
        }
        Matcher matcher = splitPattern.matcher(text);
        int cursor = 0;
        while (matcher.find()) {
            if (matcher.start() > cursor) {
                pieces.add(text.substring(cursor, matcher.start()));
            }
            pieces.add(matcher.group());
            cursor = matcher.end();
        }
        if (cursor < text.length()) {
            pieces.add(text.substring(cursor));
        }
        if (pieces.isEmpty()) {
            pieces.add("");
        }
        return pieces;
    }

    /** Maps the piece's UTF-8 bytes onto the byte-level alphabet, then merges by rank. */
    private List<Integer> byteLevelBpe(String piece) {
        if (piece.isEmpty()) {
            return List.of();
        }
        byte[] bytes = piece.getBytes(StandardCharsets.UTF_8);
        StringBuilder mapped = new StringBuilder(bytes.length);
        for (byte value : bytes) {
            mapped.append(byteToChar[value & 0xFF]);
        }
        List<String> symbols = new ArrayList<>();
        mapped.codePoints().forEach(codePoint -> symbols.add(new String(Character.toChars(codePoint))));
        while (symbols.size() > 1) {
            int bestRank = Integer.MAX_VALUE;
            int bestIndex = -1;
            for (int i = 0; i < symbols.size() - 1; i++) {
                Integer rank = ranks.get(symbols.get(i) + '\u0000' + symbols.get(i + 1));
                if (rank != null && rank < bestRank) {
                    bestRank = rank;
                    bestIndex = i;
                }
            }
            if (bestIndex < 0) {
                break;
            }
            symbols.set(bestIndex, symbols.get(bestIndex) + symbols.get(bestIndex + 1));
            symbols.remove(bestIndex + 1);
        }
        List<Integer> ids = new ArrayList<>(symbols.size());
        for (String symbol : symbols) {
            ids.add(vocabulary.getOrDefault(symbol, unknownId));
        }
        return ids;
    }

    private void read(JsonObject root) {
        JsonObject model = root.getAsJsonObject("model");
        if (model == null || !"BPE".equals(stringOr(model, "type", ""))) {
            throw new IllegalStateException("tokenizer.json is not a BPE tokenizer");
        }
        for (Map.Entry<String, JsonElement> entry : model.getAsJsonObject("vocab").entrySet()) {
            vocabulary.put(entry.getKey(), entry.getValue().getAsInt());
        }
        JsonArray merges = model.getAsJsonArray("merges");
        for (int index = 0; index < merges.size(); index++) {
            JsonElement merge = merges.get(index);
            String left;
            String right;
            if (merge.isJsonArray()) {
                JsonArray pair = merge.getAsJsonArray();
                left = pair.get(0).getAsString();
                right = pair.get(1).getAsString();
            } else {
                String[] parts = merge.getAsString().split(" ", 2);
                if (parts.length != 2) {
                    throw new IllegalStateException("unreadable merge at index " + index);
                }
                left = parts[0];
                right = parts[1];
            }
            ranks.put(left + '\u0000' + right, index);
        }
        JsonArray added = root.getAsJsonArray("added_tokens");
        if (added != null) {
            for (JsonElement element : added) {
                JsonObject token = element.getAsJsonObject();
                addedTokens.put(token.get("content").getAsString(), token.get("id").getAsInt());
            }
        }
        JsonObject post = root.getAsJsonObject("post_processor");
        if (post != null && "TemplateProcessing".equals(stringOr(post, "type", ""))) {
            readTemplate(post);
        }
        JsonObject pre = root.getAsJsonObject("pre_tokenizer");
        if (pre != null) {
            readPreTokenizer(pre);
        }
        buildByteAlphabet();
    }

    /** Reads the single-sequence template generically: specials before the body become the prefix, the rest suffixes. */
    private void readTemplate(JsonObject post) {
        JsonObject specials = post.getAsJsonObject("special_tokens");
        JsonArray single = post.getAsJsonArray("single");
        if (single == null || specials == null) {
            return;
        }
        boolean bodySeen = false;
        for (JsonElement element : single) {
            JsonObject step = element.getAsJsonObject();
            if (step.has("Sequence")) {
                bodySeen = true;
                continue;
            }
            JsonObject special = step.getAsJsonObject("SpecialToken");
            if (special == null) {
                continue;
            }
            String name = stringOr(special, "id", "");
            JsonObject definition = specials.getAsJsonObject(name);
            if (definition == null) {
                throw new IllegalStateException("template references unknown special token " + name);
            }
            int id = definition.getAsJsonArray("ids").get(0).getAsInt();
            (bodySeen ? suffix : prefix).add(id);
        }
    }

    private void readPreTokenizer(JsonObject element) {
        String type = stringOr(element, "type", "");
        if ("Sequence".equals(type)) {
            for (JsonElement child : element.getAsJsonArray("pretokenizers")) {
                readPreTokenizer(child.getAsJsonObject());
            }
            return;
        }
        if ("Split".equals(type)) {
            JsonObject pattern = element.getAsJsonObject("pattern");
            String regex = pattern != null && pattern.has("Regex") ? pattern.get("Regex").getAsString() : null;
            String behaviour = stringOr(element, "behavior", "Removed");
            if (regex != null && "Isolated".equals(behaviour)) {
                splitPattern = Pattern.compile(regex);
            }
            return;
        }
        if ("ByteLevel".equals(type) && Boolean.TRUE.equals(readBoolean(element, "add_prefix_space"))) {
            throw new IllegalStateException("add_prefix_space=true is not supported; the release does not use it");
        }
    }

    private void buildByteAlphabet() {
        List<Integer> bytes = new ArrayList<>();
        List<Integer> codePoints = new ArrayList<>();
        for (int value = '!'; value <= '~'; value++) {
            bytes.add(value);
            codePoints.add(value);
        }
        for (int value = 0xA1; value <= 0xAC; value++) {
            bytes.add(value);
            codePoints.add(value);
        }
        for (int value = 0xAE; value <= 0xFF; value++) {
            bytes.add(value);
            codePoints.add(value);
        }
        int extra = 0;
        for (int value = 0; value < 256; value++) {
            if (!bytes.contains(value)) {
                bytes.add(value);
                codePoints.add(256 + extra);
                extra++;
            }
        }
        for (int index = 0; index < bytes.size(); index++) {
            byteToChar[bytes.get(index)] = (char) (int) codePoints.get(index);
        }
    }

    private void validate() {
        if (vocabulary.isEmpty()) {
            throw new IllegalStateException("tokenizer.json has an empty vocabulary");
        }
        unknownId = addedTokens.getOrDefault("<|zonos_unk|>", 1);
        if (prefix.isEmpty() || suffix.isEmpty()) {
            throw new IllegalStateException("tokenizer.json does not describe BOS/EOS in its post-processor");
        }
    }

    private static String stringOr(JsonObject object, String key, String fallback) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : fallback;
    }

    private static Boolean readBoolean(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsBoolean() : null;
    }
}

package com.rheinmetal.tianshu.intake.repair.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Matches complete written aliases while retaining offsets into the original utterance. */
final class WrittenAliasIndex {
    private static final Pattern TOKEN = Pattern.compile("\\p{IsHan}|[[\\p{L}\\p{M}\\p{N}]&&[^\\p{IsHan}]]+|[^\\s_]");
    private final Node root = new Node();

    WrittenAliasIndex(String[][] aliases) {
        for (int id = 0; id < aliases.length; id++) {
            for (String alias : aliases[id]) {
                if (alias == null || alias.isBlank()) continue;
                Node node = root;
                for (Token token : tokens(alias)) {
                    node = node.children.computeIfAbsent(token.key, ignored -> new Node());
                }
                if (node == root) continue;
                if (node.id >= 0 && node.id != id) node.ambiguous = true;
                node.id = id;
            }
        }
    }

    List<Match> find(String text) {
        List<Token> tokens = tokens(text);
        List<Match> matches = new ArrayList<>();
        for (int start = 0; start < tokens.size(); start++) {
            Node node = root;
            for (int end = start; end < tokens.size(); end++) {
                node = node.children.get(tokens.get(end).key);
                if (node == null) break;
                if (node.id >= 0 && !node.ambiguous && (end != start || isStandalone(text, tokens.get(start)))) {
                    matches.add(new Match(node.id, tokens.get(start).start, tokens.get(end).end));
                }
            }
        }
        return matches;
    }

    // Han is tokenized by character. Inside a longer word a single character cannot establish a name.
    private static boolean isStandalone(String text, Token token) {
        if (Character.UnicodeScript.of(text.codePointAt(token.start)) != Character.UnicodeScript.HAN) return true;
        return (token.start == 0 || !Character.isLetterOrDigit(text.codePointBefore(token.start)))
                && (token.end == text.length() || !Character.isLetterOrDigit(text.codePointAt(token.end)));
    }

    private static List<Token> tokens(String text) {
        List<Token> tokens = new ArrayList<>();
        Matcher matcher = TOKEN.matcher(text);
        while (matcher.find()) {
            tokens.add(new Token(matcher.group().toLowerCase(Locale.ROOT), matcher.start(), matcher.end()));
        }
        return tokens;
    }

    record Match(int id, int start, int end) {}
    private record Token(String key, int start, int end) {}
    private static final class Node {
        final Map<String, Node> children = new HashMap<>();
        int id = -1;
        boolean ambiguous;
    }
}

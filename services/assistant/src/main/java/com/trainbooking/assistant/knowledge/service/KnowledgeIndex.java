package com.trainbooking.assistant.knowledge.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeIndex {
    public static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}]+");
    public record Entry(String id, String source, String keywords, String questionEn, String answerEn,
                        String questionAr, String answerAr) {
        public String answer(boolean arabic) { return arabic ? answerAr : answerEn; }
    }
    private final List<Entry> entries;
    private final Set<String> vocabulary;

    public KnowledgeIndex() throws IOException {
        var loaded = new ArrayList<Entry>();
        for (String file : List.of("faq", "fares", "holds-and-refunds", "using-the-site")) {
            try (var stream = new ClassPathResource("knowledge/" + file + ".md").getInputStream()) {
                for (String block : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split("(?m)^## ")) {
                    if (block.startsWith("#")) continue;
                    var lines = block.strip().lines().toList();
                    if (lines.size() != 7) throw new IOException("Invalid knowledge entry");
                    loaded.add(new Entry(lines.getFirst(), value(lines, 1), value(lines, 2), value(lines, 3),
                            value(lines, 4), value(lines, 5), value(lines, 6)));
                }
            }
        }
        entries = List.copyOf(loaded);
        if (entries.stream().map(Entry::id).distinct().count() < 40) throw new IOException("Missing FAQ topics");
        vocabulary = words(entries.stream().map(e -> e.keywords + " " + e.questionEn + " " + e.answerEn
                + " " + e.questionAr + " " + e.answerAr).collect(Collectors.joining(" ")));
    }

    private static String value(List<String> lines, int index) {
        return lines.get(index).substring(lines.get(index).indexOf(": ") + 2);
    }

    public List<Entry> entries() { return entries; }
    public Set<String> vocabulary() { return vocabulary; }

    public List<Entry> find(String query) {
        String normalized = query.strip().toLowerCase(Locale.ROOT);
        Set<String> words = words(normalized);
        return entries.stream().map(e -> new Match(e, score(e, normalized, words)))
                .filter(match -> match.score > 0).sorted(Comparator.comparingLong(Match::score).reversed())
                .limit(4).map(Match::entry).toList();
    }

    private record Match(Entry entry, long score) {}

    private static long score(Entry entry, String normalized, Set<String> words) {
        if (normalized.equals(entry.questionEn.toLowerCase(Locale.ROOT)) || normalized.equals(entry.questionAr)) return 100;
        return words(entry.keywords).stream().filter(words::contains).count() * 3
                + words(entry.questionAr).stream().filter(word -> word.length() > 3 && words.contains(word)).count();
    }

    private static Set<String> words(String text) {
        return WORD.matcher(text.toLowerCase(Locale.ROOT)).results().map(java.util.regex.MatchResult::group)
                .collect(Collectors.toUnmodifiableSet());
    }
}

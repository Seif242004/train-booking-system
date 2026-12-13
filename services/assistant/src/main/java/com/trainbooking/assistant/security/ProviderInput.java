package com.trainbooking.assistant.security;

import com.trainbooking.assistant.knowledge.service.KnowledgeIndex;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
public class ProviderInput {
    private static final Pattern CARD = Pattern.compile("(?<!\\p{Nd})(?:\\p{Nd}[ -]?){12,18}\\p{Nd}(?!\\p{Nd})");
    private static final Pattern MAIL = Pattern.compile("[\\p{L}\\p{N}._%+\\-]+@[\\p{L}\\p{N}.\\-]+");
    private static final Pattern PHONE = Pattern.compile("(?<![\\p{L}\\p{Nd}])(?:\\+?\\p{Nd}[(). /-]*){7,15}(?!\\p{Nd})");
    private static final Pattern DATE = Pattern.compile("(?<!\\p{Nd})[0-9]{4}-[0-9]{2}-[0-9]{2}(?!\\p{Nd})");
    private static final Pattern TOKEN = Pattern.compile("(?i)(?:bearer\\s+\\S+|(?:sk|nvapi)[-_][a-z0-9_-]{8,}|[a-z0-9_+/=.\\-]{24,})");
    private static final Pattern URL = Pattern.compile("(?i)(?:[a-z][a-z0-9+.-]*://|mailto:|www\\.|/(?:admin|assistant|bookings|trips|internal)(?:/|\\b)|\\b[a-z0-9-]+\\.(?:com|org|net|io|ai|gov|eg)\\b)");
    private static final Pattern NUMERIC = Pattern.compile("\\p{Nd}+(?:[.,:/+\\-]\\p{Nd}+)*");
    private static final Pattern LIVE_VALUE = Pattern.compile(
            "(?iu)\\p{Nd}{1,2}:\\p{Nd}{2}|\\p{Nd}{4}-\\p{Nd}{2}-\\p{Nd}{2}"
            + "|[\\p{Sc}]\\s*\\p{Nd}|\\p{Nd}+(?:[.,]\\p{Nd}+)?\\s*(?:egp|usd|eur|gbp|pounds?|dollars?)\\b");
    private static final Pattern PIECE = Pattern.compile("[\\p{L}\\p{M}]+|[0-9]{4}-[0-9]{2}-[0-9]{2}|[0-9]+|[?!.,]");
    private static final Set<String> GENERAL = Set.of(("hi hello hey thanks thank you please can could would i we my your me us "
            + "the to for on in and via with from a an is are am do does how what which when why where who much many "
            + "find show list give plan journey trip trips train trains stations stops transfer change connect connection "
            + "today tomorrow morning afternoon evening tonight north south next seats fare price quote booking bookings "
            + "details numbers number id ticket tickets calendar search help hold class standing first second third "
            + "yes no want need about tell see go travel buy between arriving departing times available own refund "
            + "status cost after before direct egypt cairo alexandria luxor aswan giza tanta mansoura").split(" "));
    private final Properties copy = new Properties();
    private final KnowledgeIndex knowledge;
    private final Pattern password;
    private final Pattern travel;
    private final Set<String> arabicRail;

    public ProviderInput(KnowledgeIndex knowledge) throws IOException {
        this.knowledge = knowledge;
        try (var in = new ClassPathResource("knowledge/locale.properties").getInputStream()) {
            copy.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        password = Pattern.compile("(?iu)\\b(?:pass\\s*word|passwd|passcode|pwd|pin)\\b|"
                + copy.getProperty("password.ar"));
        travel = Pattern.compile("(?iu)\\b(?:station|train|trip|journey|fare|travel|from|via|seat map)s?\\b|"
                + copy.getProperty("search.ar"));
        arabicRail = Set.copyOf(Arrays.asList(copy.getProperty("rail.ar").split(" ")));
    }

    public String reply(String key, boolean arabic) { return copy.getProperty(key + (arabic ? ".ar" : ".en")); }

    public boolean arabic(String text) {
        return text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.ARABIC
                && Character.isLetter(cp));
    }

    public boolean travel(String text) { return travel.matcher(text).find(); }

    public boolean blocked(String raw) {
        String text = canonical(raw);
        if (password.matcher(text).find() || TOKEN.matcher(text).find()) return true;
        Matcher candidates = CARD.matcher(text);
        while (candidates.find()) if (luhn(candidates.group())) return true;
        return false;
    }

    // Dates are kept as dates. Identifiers are only forwarded in a short rail request with an explicit ID label.
    public String clean(String raw, String... identity) {
        String text = canonical(raw).toLowerCase(Locale.ROOT);
        for (String value : identity) {
            if (value == null || value.isBlank()) continue;
            for (String name : value.toLowerCase(Locale.ROOT).split("\\s+")) {
                if (!name.isBlank()) text = text.replaceAll("(?<![\\p{L}\\p{N}])" + Pattern.quote(name)
                        + "(?![\\p{L}\\p{N}])", " ");
            }
        }
        text = URL.matcher(MAIL.matcher(text).replaceAll(" ")).replaceAll(" ");
        // Mask each date before deleting phone-like digit sequences, then restore the locally validated shape.
        var dates = new java.util.ArrayList<String>();
        Matcher date = DATE.matcher(text);
        text = date.replaceAll(match -> {
            dates.add(match.group());
            return " __date__ ";
        });
        text = PHONE.matcher(text).replaceAll(" ");
        Matcher piece = Pattern.compile("__date__|" + PIECE.pattern()).matcher(text);
        StringBuilder safe = new StringBuilder();
        int nextDate = 0;
        boolean id = false;
        while (piece.find()) {
            String word = piece.group();
            if (word.equals("__date__") && nextDate < dates.size()) {
                safe.append(dates.get(nextDate++)).append(' ');
            } else if (GENERAL.contains(word) || arabicRail.contains(word) || knowledge.vocabulary().contains(word)
                    || word.matches("[?!.,]") || word.matches(id ? "[0-9]{1,12}" : "[0-9]{1,2}")) {
                safe.append(word).append(' ');
            }
            id = word.equals("id") || word.equals("booking") || word.equals("trip");
        }
        return safe.toString().strip();
    }

    // All live facts are rendered in cards. FAQ prose may reuse numeric policy facts from the retrieved entries.
    public boolean grounded(String candidate, String evidence) {
        if (candidate.isBlank() || candidate.length() > 2_000 || blocked(candidate)
                || URL.matcher(candidate).find() || MAIL.matcher(candidate).find()
                || LIVE_VALUE.matcher(canonical(candidate)).find()) return false;
        Set<String> allowed = NUMERIC.matcher(canonical(evidence)).results().map(java.util.regex.MatchResult::group)
                .collect(java.util.stream.Collectors.toSet());
        return NUMERIC.matcher(canonical(candidate)).results().allMatch(number -> allowed.contains(number.group()));
    }

    private static String canonical(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\p{Cf}", "");
        StringBuilder asciiDigits = new StringBuilder();
        normalized.codePoints().forEach(cp -> {
            int digit = Character.digit(cp, 10);
            asciiDigits.appendCodePoint(digit >= 0 ? '0' + digit : cp);
        });
        return asciiDigits.toString();
    }

    private static boolean luhn(String input) {
        int total = 0;
        boolean doubleDigit = false;
        for (int index = input.length() - 1; index >= 0; index--) {
            int digit = Character.digit(input.charAt(index), 10);
            if (digit < 0) continue;
            int value = doubleDigit ? digit * 2 : digit;
            total += value > 9 ? value - 9 : value;
            doubleDigit = !doubleDigit;
        }
        return total % 10 == 0;
    }
}

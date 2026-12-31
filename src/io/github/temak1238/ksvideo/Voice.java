// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Understands "Play Sintel on the player" and picks the title that was meant. */
final class Voice {
    static final class Request {
        final String title;
        /** "movie", "show" or null when the words left it open. */
        final String type;

        Request(String title, String type) {
            this.title = title;
            this.type = type;
        }
    }

    /** One title to play, or null and the titles to choose from. */
    static final class Found {
        Item play;
        List<Item> choices = new ArrayList<>();
    }

    private static final Pattern COMMAND = Pattern.compile(
        "(?:bitte |please )?(?:spiele?|starte?|play|watch)(?: (?:bitte|mal|mir|uns|please))*"
            + "( den film| die serie| the movie| the film| the show| the series)? (.+?)"
            + " (?:im|in dem|auf dem|mit dem|on|in|with)(?: the)? (?:kiosk[ -]?)?player(?: (?:ab|bitte|please))*",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final List<String> NUMBERS = Arrays.asList("eins one", "zwei two ii", "drei three iii", "vier four iv",
        "funf five", "sechs six vi", "sieben seven vii", "acht eight viii", "neun nine ix", "zehn ten");
    private static final List<String> ARTICLES = Arrays.asList("der", "die", "das", "the", "a", "an");

    private Voice() {}

    /** Null for everything that does not ask for a title on this player. */
    static Request parse(String command) {
        String said = command.replaceAll("[\"„“”.,!?]+", " ").replaceAll("\\s+", " ").trim();
        // Nobody says more than this, and the pattern has to stay quick.
        if (said.length() > 200) return null;
        Matcher m = COMMAND.matcher(said);
        if (!m.matches()) return null;
        String kind = m.group(1) == null ? "" : m.group(1).toLowerCase(Locale.ROOT);
        return new Request(m.group(2).trim(), kind.isEmpty() ? null
            : kind.endsWith("film") || kind.endsWith("movie") ? "movie" : "show");
    }

    /** The words of a title without case, accents, punctuation and the article in front. Numbers become digits. */
    static List<String> words(String title) {
        String plain = Normalizer.normalize(title.toLowerCase(Locale.ROOT).replace("ß", "ss"), Normalizer.Form.NFD)
            .replaceAll("\\p{M}+", "").replaceAll("['’]", "");
        List<String> out = new ArrayList<>();
        for (String w : plain.split("[^\\p{L}\\p{N}]+")) {
            if (w.isEmpty() || "und".equals(w) || "and".equals(w)) continue;
            String word = w;
            for (int i = 0; i < NUMBERS.size(); i++) {
                if (Arrays.asList(NUMBERS.get(i).split(" ")).contains(w)) word = String.valueOf(i + 1);
            }
            out.add(word);
        }
        if (out.size() > 1 && ARTICLES.contains(out.get(0))) out.remove(0);
        return out;
    }

    /** Only a title that is clearly meant is played. In doubt the person chooses. */
    static Found pick(List<Item> results, Request r) {
        Found f = new Found();
        List<String> keys = new ArrayList<>();
        for (Item i : results) {
            if ((r.type == null || r.type.equals(i.type)) && !keys.contains(i.key)) {
                keys.add(i.key);
                f.choices.add(i);
            }
        }
        List<String> wanted = words(r.title);
        if (wanted.isEmpty()) return f;
        int same = 0;
        for (Item i : f.choices) {
            if (!words(i.title).equals(wanted)) continue;
            same++;
            f.play = i;
        }
        if (same > 1) f.play = null;
        if (same == 0 && f.choices.size() == 1 && words(f.choices.get(0).title).containsAll(wanted)) f.play = f.choices.get(0);
        return f;
    }
}

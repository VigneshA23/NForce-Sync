package com.nforceone.sync.ai.service;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Deterministic small talk (greetings, "how are you", thanks) answered without retrieval or a
 * model call. Only a message that is <i>entirely</i> small talk matches — "hi, how do I submit my
 * EOD" is a real question and still goes through retrieval.
 *
 * <p>The time of day comes from the browser's IANA time zone, which the client sends with each
 * chat request. The value is untrusted: a missing, blank, over-long or unknown zone yields a
 * plain "Hi" with no time of day, because a wrong "Good morning" is worse than a neutral one.
 */
final class SmallTalk {

    enum Kind { GREETING, HOW_ARE_YOU, THANKS }

    private static final int MAX_ZONE_CHARS = 64;

    private static final String OPENER =
            "(?:hi|hello|hey|hiya|yo|greetings|good\\s*(?:morning|afternoon|evening|day|night))";

    // "hi", "good morning", "hello there", "hey, hi again" ...
    private static final Pattern GREETING = Pattern.compile(
            "^" + OPENER + "(?:[,!.\\s]+(?:" + OPENER + "|there|again|all|everyone|team))*[!.\\s]*$",
            Pattern.CASE_INSENSITIVE);

    // "how are you", "hi, how are you doing?", "how's it going", "what's up" ...
    private static final Pattern HOW_ARE_YOU = Pattern.compile(
            "^(?:" + OPENER + "[,!.\\s]+)*"
                    + "(?:how\\s*(?:are|r)\\s*(?:you|u)(?:\\s+doing)?(?:\\s+today)?"
                    + "|how(?:'|’)?s\\s+it\\s+going|how\\s+is\\s+it\\s+going"
                    + "|how\\s+do\\s+you\\s+do|what(?:'|’)?s\\s+up|wassup|sup)"
                    + "[?!.\\s]*$",
            Pattern.CASE_INSENSITIVE);

    // "thanks", "thank you so much", "ok thanks", "thx!" ...
    private static final Pattern THANKS = Pattern.compile(
            "^(?:(?:ok(?:ay)?|great|cool|perfect|got\\s+it|awesome|nice)[,!.\\s]+)?"
                    + "(?:thanks|thank\\s*you|thx|ty|many\\s+thanks|cheers)"
                    + "(?:\\s+(?:a\\s+lot|so\\s+much|very\\s+much|a\\s+ton|again))?"
                    + "(?:[,!.\\s]+(?:thanks|thank\\s*you|that\\s+helps|that\\s+helped|it\\s+helps))?[!.\\s]*$",
            Pattern.CASE_INSENSITIVE);

    private SmallTalk() {
    }

    static Optional<Kind> classify(String message) {
        if (message == null) {
            return Optional.empty();
        }
        String text = message.trim();
        if (text.isEmpty()) {
            return Optional.empty();
        }
        if (THANKS.matcher(text).matches()) {
            return Optional.of(Kind.THANKS);
        }
        if (HOW_ARE_YOU.matcher(text).matches()) {
            return Optional.of(Kind.HOW_ARE_YOU);
        }
        if (GREETING.matcher(text).matches()) {
            return Optional.of(Kind.GREETING);
        }
        return Optional.empty();
    }

    /** The reply text. {@code timeZone} is the untrusted browser zone id; {@code now} is injected for tests. */
    static String reply(Kind kind, String fullName, String timeZone, Instant now) {
        String firstName = firstName(fullName);
        String opener = opener(timeZone, now);
        String namePart = firstName == null ? "" : " " + firstName;

        return switch (kind) {
            case GREETING -> opener + (firstName == null ? "" : ", " + firstName) + "! How can I help you today?";
            case HOW_ARE_YOU -> opener + (firstName == null ? "" : ", " + firstName)
                    + "! I'm doing well, thanks for asking. How can I help you today?";
            case THANKS -> "You're welcome" + (firstName == null ? "" : "," + namePart)
                    + "! Let me know if there's anything else I can help with.";
        };
    }

    /** "Good morning" / "Good afternoon" / "Good evening", or "Hi" when the zone is unusable. */
    static String opener(String timeZone, Instant now) {
        Optional<ZoneId> zone = parseZone(timeZone);
        if (zone.isEmpty()) {
            return "Hi";
        }
        int hour = ZonedDateTime.ofInstant(now, zone.get()).getHour();
        if (hour < 12) {
            return "Good morning";
        }
        if (hour < 17) {
            return "Good afternoon";
        }
        return "Good evening";
    }

    static Optional<ZoneId> parseZone(String timeZone) {
        if (timeZone == null) {
            return Optional.empty();
        }
        String id = timeZone.trim();
        if (id.isEmpty() || id.length() > MAX_ZONE_CHARS) {
            return Optional.empty();
        }
        try {
            return Optional.of(ZoneId.of(id));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }

    private static String firstName(String fullName) {
        if (fullName == null || fullName.isBlank()) {
            return null;
        }
        String first = fullName.trim().split("\\s+")[0];
        return first.isBlank() ? null : first;
    }
}

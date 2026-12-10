package com.nforceone.sync.ai.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SmallTalkTest {

    // 2026-12-10T04:30:00Z = 10:00 in Asia/Kolkata (+05:30), 23:30 the previous day in America/New_York
    private static final Instant MORNING_IST = Instant.parse("2026-12-10T04:30:00Z");
    // 2026-12-10T09:30:00Z = 15:00 in Asia/Kolkata
    private static final Instant AFTERNOON_IST = Instant.parse("2026-12-10T09:30:00Z");
    // 2026-12-10T14:30:00Z = 20:00 in Asia/Kolkata
    private static final Instant EVENING_IST = Instant.parse("2026-12-10T14:30:00Z");

    @ParameterizedTest
    @ValueSource(strings = {"hi", "Hello", "hey!", "good morning", "Good Afternoon", "good evening!",
            "hi there", "hello team", "hey, hi again", "Hiya", "yo"})
    void classifiesStandaloneGreetings(String message) {
        assertEquals(Optional.of(SmallTalk.Kind.GREETING), SmallTalk.classify(message));
    }

    @ParameterizedTest
    @ValueSource(strings = {"how are you", "How are you?", "how r u", "hi, how are you doing?",
            "hello how are you today", "good morning, how are you?", "how's it going", "what's up"})
    void classifiesHowAreYou(String message) {
        assertEquals(Optional.of(SmallTalk.Kind.HOW_ARE_YOU), SmallTalk.classify(message));
    }

    @ParameterizedTest
    @ValueSource(strings = {"thanks", "Thank you", "thank you so much!", "thx", "ok thanks",
            "great, thanks", "thanks a lot", "cheers"})
    void classifiesThanks(String message) {
        assertEquals(Optional.of(SmallTalk.Kind.THANKS), SmallTalk.classify(message));
    }

    @ParameterizedTest
    @ValueSource(strings = {"hi, how do I submit my EOD", "hello can you help me reset my password",
            "thanks, but how do I approve an entry", "how are you able to read my EOD",
            "good morning what is overtime", "how do I add a user", "", "   "})
    void realQuestionsAreNotSmallTalk(String message) {
        assertTrue(SmallTalk.classify(message).isEmpty(), message);
    }

    @Test
    void nullMessageIsNotSmallTalk() {
        assertTrue(SmallTalk.classify(null).isEmpty());
    }

    @Test
    void openerFollowsTheBrowserTimeZone() {
        assertEquals("Good morning", SmallTalk.opener("Asia/Kolkata", MORNING_IST));
        assertEquals("Good afternoon", SmallTalk.opener("Asia/Kolkata", AFTERNOON_IST));
        assertEquals("Good evening", SmallTalk.opener("Asia/Kolkata", EVENING_IST));
        // Same instant, different zone, different part of the day.
        assertEquals("Good evening", SmallTalk.opener("America/New_York", MORNING_IST));
    }

    @Test
    void boundariesAreNoonAndFivePm() {
        assertEquals("Good morning", SmallTalk.opener("UTC", Instant.parse("2026-12-10T11:59:00Z")));
        assertEquals("Good afternoon", SmallTalk.opener("UTC", Instant.parse("2026-12-10T12:00:00Z")));
        assertEquals("Good afternoon", SmallTalk.opener("UTC", Instant.parse("2026-12-10T16:59:00Z")));
        assertEquals("Good evening", SmallTalk.opener("UTC", Instant.parse("2026-12-10T17:00:00Z")));
    }

    @Test
    void missingOrInvalidZoneFallsBackToPlainHi() {
        assertEquals("Hi", SmallTalk.opener(null, MORNING_IST));
        assertEquals("Hi", SmallTalk.opener("", MORNING_IST));
        assertEquals("Hi", SmallTalk.opener("   ", MORNING_IST));
        assertEquals("Hi", SmallTalk.opener("Not/AZone", MORNING_IST));
        assertEquals("Hi", SmallTalk.opener("x".repeat(200), MORNING_IST));
    }

    @Test
    void greetingReplyUsesFirstNameAndTimeOfDay() {
        assertEquals("Good morning, Priya! How can I help you today?",
                SmallTalk.reply(SmallTalk.Kind.GREETING, "Priya Sharma", "Asia/Kolkata", MORNING_IST));
        assertEquals("Good afternoon, Priya! How can I help you today?",
                SmallTalk.reply(SmallTalk.Kind.GREETING, "  Priya   Sharma ", "Asia/Kolkata", AFTERNOON_IST));
    }

    @Test
    void replyWithoutNameOrZoneStillReadsNaturally() {
        assertEquals("Hi! How can I help you today?",
                SmallTalk.reply(SmallTalk.Kind.GREETING, null, null, MORNING_IST));
        assertEquals("Hi, Priya! How can I help you today?",
                SmallTalk.reply(SmallTalk.Kind.GREETING, "Priya", "bogus", MORNING_IST));
    }

    @Test
    void howAreYouAndThanksReplies() {
        assertEquals("Good evening, Priya! I'm doing well, thanks for asking. How can I help you today?",
                SmallTalk.reply(SmallTalk.Kind.HOW_ARE_YOU, "Priya Sharma", "Asia/Kolkata", EVENING_IST));
        assertEquals("You're welcome, Priya! Let me know if there's anything else I can help with.",
                SmallTalk.reply(SmallTalk.Kind.THANKS, "Priya Sharma", "Asia/Kolkata", EVENING_IST));
        assertEquals("You're welcome! Let me know if there's anything else I can help with.",
                SmallTalk.reply(SmallTalk.Kind.THANKS, null, null, EVENING_IST));
    }
}

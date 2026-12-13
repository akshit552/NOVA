package com.music.bitchord.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeGreetingTest {

    @Test
    fun `blank name returns fallback title regardless of hour`() {
        assertEquals("Listen Now", formatHomeGreeting("", hourOfDay = 8))
        assertEquals("Listen Now", formatHomeGreeting("   ", hourOfDay = 14))
        assertEquals("Listen Now", formatHomeGreeting("", hourOfDay = 20))
    }

    @Test
    fun `morning hours return good morning greeting with trimmed name`() {
        assertEquals("Good morning, Akshit", formatHomeGreeting("  Akshit  ", hourOfDay = 5))
        assertEquals("Good morning, Akshit", formatHomeGreeting("Akshit", hourOfDay = 9))
        assertEquals("Good morning, Akshit", formatHomeGreeting("Akshit", hourOfDay = 11))
    }

    @Test
    fun `afternoon hours return good afternoon greeting`() {
        assertEquals("Good afternoon, Akshit", formatHomeGreeting("Akshit", hourOfDay = 12))
        assertEquals("Good afternoon, Akshit", formatHomeGreeting("Akshit", hourOfDay = 14))
        assertEquals("Good afternoon, Akshit", formatHomeGreeting("Akshit", hourOfDay = 16))
    }

    @Test
    fun `evening and night hours return good evening greeting`() {
        assertEquals("Good evening, Akshit", formatHomeGreeting("Akshit", hourOfDay = 17))
        assertEquals("Good evening, Akshit", formatHomeGreeting("Akshit", hourOfDay = 21))
        assertEquals("Good evening, Akshit", formatHomeGreeting("Akshit", hourOfDay = 0))
        assertEquals("Good evening, Akshit", formatHomeGreeting("Akshit", hourOfDay = 4))
    }
}

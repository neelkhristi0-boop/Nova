package com.laughterlabs.nova

import com.laughterlabs.nova.AgentRules.Tap
import org.junit.Assert.*
import org.junit.Test

class AgentRulesTest {
    @Test fun moneyIsNeverTapped() {
        for (l in listOf("Pay ₹500", "Proceed to Pay", "Place order", "Buy now", "Send money"))
            assertEquals(l, Tap.USER_MUST_DO, AgentRules.judgeTap(l, "send money to rahul and pay"))
    }
    @Test fun riskyAsksFirst() {
        for (l in listOf("Delete chat", "Post", "Uninstall", "Allow")) assertEquals(l, Tap.ASK, AgentRules.judgeTap(l, "do it"))
    }
    @Test fun sendOnlyWhenAsked() {
        assertEquals(Tap.OK, AgentRules.judgeTap("Send", "open claude and write a message hello"))
        assertEquals(Tap.ASK, AgentRules.judgeTap("Send", "open claude"))
        assertEquals(Tap.OK, AgentRules.judgeTap("Search", "open youtube"))
    }
    @Test fun privateApps() {
        for (p in listOf("com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm", "com.sbi.SBIFreedomPlus.bank", "com.nextbillion.groww"))
            assertTrue(p, AgentRules.isPrivateApp(p))
        for (p in listOf("com.whatsapp", "com.google.android.gm", "com.anthropic.claude", "com.instagram.android"))
            assertFalse(p, AgentRules.isPrivateApp(p))
    }
    @Test fun multiStep() {
        assertTrue(AgentRules.isMultiStep("open instagram and search cnc machining"))
        assertFalse(AgentRules.isMultiStep("message rahul saying come home and call me"))
        assertFalse(AgentRules.isMultiStep("open whatsapp"))
    }
    @Test fun openAndType() {
        assertEquals(AgentRules.OpenAndType("claude", "hello there"), AgentRules.openAndType("open claude and write a message hello there"))
        assertNull(AgentRules.openAndType("open claude"))
    }
    @Test fun mail() {
        assertEquals(AgentRules.Mail("rahul", "drawing", "please check it"), AgentRules.mail("write a mail to rahul about drawing saying please check it"))
        assertEquals(AgentRules.Mail("rahul", "", "hi"), AgentRules.mail("open gmail and write an email to rahul saying hi"))
        assertNull(AgentRules.mail("open gmail"))
    }
    @Test fun keepsCapitals() = assertEquals("I am at GIDC", AgentRules.original("Message Rahul saying I am at GIDC", "i am at gidc"))
    @Test fun findsJson() = assertEquals("{\"a\":1}", AgentRules.jsonIn("```json\n{\"a\":1}\n```"))
    @Test fun quick() {
        for (t in listOf("open WhatsApp", "open google maps", "flashlight on", "go back", "scroll down", "volume up")) assertTrue(t, AgentRules.isQuick(t))
        for (t in listOf("open claude and", "open the", "message rahul hi", "call rahul", "search cnc")) assertFalse(t, AgentRules.isQuick(t))
    }
    @Test fun firstApp() {
        assertEquals("instagram", AgentRules.firstApp("Open Instagram and search CNC"))
        assertNull(AgentRules.firstApp("open instagram"))
    }
}

package com.vector.messenger

import com.vector.core.ghost.*
import com.vector.messenger.telegram.provider.*
import org.junit.Assert.*
import org.junit.Test

class TelegramOnlinePrivacyTest {
    private val all=PrivacyRule.Other("{\"@type\":\"userPrivacySettingRuleAllowAll\"}",predicate=PrivacyPredicate.AllowAll)
    @Test fun globalRestrictionPreservesExplicitExceptionsAndFullRestorableBaseline() {
        val opaque=PrivacyRule.Other("{\"@type\":\"futureRule\",\"x\":1}")
        val baseline=listOf(PrivacyRule.AllowUsers(setOf(99)),PrivacyRule.DenyUsers(setOf(77)),all,opaque)
        val request=OnlinePrivacyRequest(true,setOf(10),setOf(11))
        val result=telegramStatusRules(baseline,request)
        assertEquals(VisibilityDecision.Restricted,visibilityDecision(result,10))
        assertEquals(VisibilityDecision.Allowed,visibilityDecision(result,11))
        assertEquals(VisibilityDecision.Allowed,visibilityDecision(result,99))
        assertEquals(VisibilityDecision.Restricted,visibilityDecision(result,77))
        assertEquals(VisibilityDecision.Restricted,visibilityDecision(result,123))
        assertTrue(result.contains(opaque));assertTrue(result.contains(all))
        assertTrue(telegramStatusRulesMatch(result,result,request))
        assertEquals(4,baseline.size)
        assertFalse(telegramStatusRulesMatch(result,result.filterNot {it==opaque},request))
    }
    @Test fun selectiveExclusionsPreserveOtherUsersAndRejectUnconfirmedRules() {
        val baseline=listOf(PrivacyRule.AllowUsers(setOf(10,99)),PrivacyRule.DenyUsers(setOf(77)),all)
        val request=OnlinePrivacyRequest(restrictedUsers=setOf(10,11))
        val expected=telegramStatusRules(baseline,request)
        val normalized=listOf(PrivacyRule.AllowUsers(setOf(99)),PrivacyRule.DenyUsers(setOf(10,11,77)),all)
        assertTrue(telegramStatusRulesMatch(expected,normalized,request))
        assertFalse(telegramStatusRulesMatch(expected,baseline,request))
        assertFalse(telegramStatusRulesMatch(expected,listOf(PrivacyRule.DenyUsers(setOf(10,11)),all),request))
        assertEquals(baseline,telegramStatusRules(baseline,OnlinePrivacyRequest()))
    }
    @Test fun limitsAndContradictoryExceptionsAreRejected() {
        assertThrows(IllegalArgumentException::class.java){OnlinePrivacyRequest(true,setOf(10),setOf(10))}
        assertThrows(IllegalArgumentException::class.java){telegramStatusRules(listOf(PrivacyRule.AllowUsers((1L..1000L).toSet()),all),OnlinePrivacyRequest(true,setOf(2000)))}
    }
}

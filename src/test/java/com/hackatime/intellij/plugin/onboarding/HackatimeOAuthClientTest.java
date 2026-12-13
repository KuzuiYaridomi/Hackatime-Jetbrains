package com.hackatime.intellij.plugin.onboarding;

import org.junit.Test;

import static org.junit.Assert.assertTrue;

/** KI-59: failed requests give the user a next step instead of the raw response body. */
public class HackatimeOAuthClientTest {

    @Test
    public void hintMatchesStatus() {
        assertTrue(HackatimeOAuthClient.nextStepHint(401).contains("logging in again"));
        assertTrue(HackatimeOAuthClient.nextStepHint(429).contains("Wait a minute"));
        assertTrue(HackatimeOAuthClient.nextStepHint(503).contains("few minutes"));
        assertTrue(HackatimeOAuthClient.nextStepHint(418).contains("idea.log"));
    }
}

package io.tesobe.consent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.tesobe.providers.OBPApiClient;
import jakarta.ws.rs.core.Response;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.models.KeycloakSession;
import org.mockito.ArgumentCaptor;

/**
 * Consent ids and consent request ids come from the TPP and the browser. A JAX-RS UriBuilder reads "{x}" in a
 * query value as a template, so such a value must be refused, not passed on.
 */
class ConsentIdCharactersTest {

    private final ConsentFlowHarness.FakeSingleUseObjects store = new ConsentFlowHarness.FakeSingleUseObjects();

    @Test
    void aConsentRequestIdWithBracesIsRefusedInsteadOfBreakingTheRedirect() {
        ConsentFlowHarness browser = new ConsentFlowHarness(mock(OBPApiClient.class), store, "browser-1")
                .request("consent_request_id", "{x}");

        browser.authenticator.authenticate(browser.context);

        verify(browser.context).failure(AuthenticationFlowError.ACCESS_DENIED);
        verify(browser.context, never()).challenge(any());
    }

    @Test
    void aUkConsentIdWithBracesIsRefusedInsteadOfBreakingTheRedirect() {
        ConsentFlowHarness browser = new ConsentFlowHarness(mock(OBPApiClient.class), store, "browser-1")
                .request("consent_id", "{x}");

        browser.authenticator.authenticate(browser.context);

        verify(browser.context).failure(AuthenticationFlowError.ACCESS_DENIED);
        verify(browser.context, never()).challenge(any());
    }

    @Test
    void thePortalRedirectCarriesTheConsentRequestAndTheEncodedReturnAddress() {
        ConsentFlowHarness browser = new ConsentFlowHarness(mock(OBPApiClient.class), store, "browser-1")
                .request("consent_request_id", "8ca8a7e4-6d02-40e3-a129-0b2bf89de9f0")
                .request("bank_id", "gh.29.uk");

        browser.authenticator.authenticate(browser.context);

        ArgumentCaptor<Response> redirect = ArgumentCaptor.forClass(Response.class);
        verify(browser.context).challenge(redirect.capture());
        String portal = ConsentFlowHarness.location(redirect.getValue());
        assertTrue(portal.startsWith("http://portal.example/login/keycloak?"), portal);
        assertTrue(portal.contains("consent_request_id=8ca8a7e4-6d02-40e3-a129-0b2bf89de9f0"), portal);
        assertTrue(portal.contains("bank_id=gh.29.uk"), portal);
        assertTrue(portal.contains("oidc_return_url=https%3A%2F%2Fkc.example%2Frealms%2Fobp%2Fconsent-callback%3Fchallenge%3D"
                + browser.challenge()), portal);
    }

    @Test
    void theCallbackRefusesAConsentIdWithBraces() {
        KeycloakSession session = sessionWithChallenge("c1");

        Response response = new ConsentCallbackResourceProviderFactory.Callback(session)
                .callback("c1", "ACCEPTED", "{x}");

        assertEquals(400, response.getStatus());
    }

    @Test
    void theCallbackRefusesAConsentStatusWithBraces() {
        KeycloakSession session = sessionWithChallenge("c1");

        Response response = new ConsentCallbackResourceProviderFactory.Callback(session)
                .callback("c1", "{ACCEPTED}", "9d429899-24f5-42c8-8565-943ffa6a7945");

        assertEquals(400, response.getStatus());
    }

    @Test
    void theCallbackForwardsTheAnswerToTheFlow() {
        KeycloakSession session = sessionWithChallenge("c1");

        Response response = new ConsentCallbackResourceProviderFactory.Callback(session)
                .callback("c1", "ACCEPTED", "9d429899-24f5-42c8-8565-943ffa6a7945");

        assertEquals(303, response.getStatus());
        assertEquals(ConsentFlowHarness.ACTION_URL
                + "&challenge=c1&consent_status=ACCEPTED&consent_id=9d429899-24f5-42c8-8565-943ffa6a7945",
                ConsentFlowHarness.location(response));
    }

    private KeycloakSession sessionWithChallenge(String challenge) {
        Map<String, String> stored = new HashMap<>();
        stored.put("actionUrl", ConsentFlowHarness.ACTION_URL);
        store.put(ObpConsentAuthenticator.CHALLENGE_KEY_PREFIX + challenge, 600, stored);
        KeycloakSession session = mock(KeycloakSession.class);
        when(session.singleUseObjects()).thenReturn(store);
        return session;
    }
}

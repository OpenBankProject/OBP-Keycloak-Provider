package io.tesobe.consent;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.tesobe.providers.OBPApiClient;
import org.junit.jupiter.api.Test;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.models.UserModel;

/**
 * The PSU is the user OBP-API names on the consent: the user from the configured OBP_AUTHUSER_PROVIDER with the
 * consent's user_id, found through this provider's user federation. A username alone is not enough.
 */
class ConsentPsuTest {

    static final String REQUEST_ID = "8ca8a7e4-6d02-40e3-a129-0b2bf89de9f0";
    static final String CONSENT_ID = "9d429899-24f5-42c8-8565-943ffa6a7945";
    static final String USER_ID = "9ca9a7e4-6d02-40e3-a129-0b2bf89de9b1";

    private final OBPApiClient api = mock(OBPApiClient.class);
    private final ConsentFlowHarness browser =
            new ConsentFlowHarness(api, new ConsentFlowHarness.FakeSingleUseObjects(), "browser-1")
                    .request("consent_request_id", REQUEST_ID);

    static ObjectNode consent(String provider, String userId) {
        ObjectNode consent = new ObjectMapper().createObjectNode();
        consent.put("consent_id", CONSENT_ID);
        consent.put("status", "ACCEPTED");
        consent.put("consent_request_id", REQUEST_ID);
        consent.put("client_id", ConsentFlowHarness.CLIENT_ID);
        consent.put("username", "felixsmith");
        consent.put("provider", provider);
        consent.put("user_id", userId);
        return consent;
    }

    static UserModel user(String keycloakId) {
        UserModel user = mock(UserModel.class);
        when(user.getId()).thenReturn(keycloakId);
        when(user.getUsername()).thenReturn("felixsmith");
        return user;
    }

    private void logIn(ObjectNode consent, UserModel found) {
        when(api.getOidcConsent(CONSENT_ID)).thenReturn(consent);
        when(browser.users.getUserByUsername(browser.realm, "felixsmith")).thenReturn(found);
        browser.authenticator.authenticate(browser.context);
        browser.returnFromPortal("ACCEPTED", CONSENT_ID);
        browser.authenticator.action(browser.context);
    }

    @Test
    void theFederatedUserWithTheConsentsUserIdLogsIn() {
        UserModel psu = user("f:obp-component:" + USER_ID);

        logIn(consent(ConsentFlowHarness.PROVIDER, USER_ID), psu);

        verify(browser.context).setUser(psu);
        verify(browser.context).success();
    }

    @Test
    void aConsentGivenByAUserOfAnotherProviderIsRefused() {
        logIn(consent("https://some-other-idp.example", USER_ID), user("f:obp-component:" + USER_ID));

        verify(browser.context).failure(AuthenticationFlowError.ACCESS_DENIED);
        verify(browser.context, never()).setUser(any());
    }

    @Test
    void aLocalKeycloakUserWithTheSameUsernameIsRefused() {
        logIn(consent(ConsentFlowHarness.PROVIDER, USER_ID), user("5b0e6f2c-local-keycloak-user"));

        verify(browser.context).failure(AuthenticationFlowError.ACCESS_DENIED);
        verify(browser.context, never()).setUser(any());
    }

    @Test
    void aFederatedUserWithAnotherUserIdIsRefused() {
        logIn(consent(ConsentFlowHarness.PROVIDER, USER_ID), user("f:obp-component:another-user-id"));

        verify(browser.context).failure(AuthenticationFlowError.ACCESS_DENIED);
        verify(browser.context, never()).setUser(any());
    }

    @Test
    void aConsentWithoutAUserIdIsRefused() {
        logIn(consent(ConsentFlowHarness.PROVIDER, null), user("f:obp-component:" + USER_ID));

        verify(browser.context).failure(AuthenticationFlowError.ACCESS_DENIED);
        verify(browser.context, never()).setUser(any());
    }
}

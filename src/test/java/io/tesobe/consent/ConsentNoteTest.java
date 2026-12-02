package io.tesobe.consent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.tesobe.providers.OBPApiClient;
import org.junit.jupiter.api.Test;
import org.keycloak.models.UserModel;

/**
 * The consent id belongs to the client that asked for the consent. The SSO user session is shared by every
 * client the PSU logs in to, so the id must not be written there.
 */
class ConsentNoteTest {

    @Test
    void theConsentIdIsAClientSessionNoteAndNotAUserSessionNote() {
        OBPApiClient api = mock(OBPApiClient.class);
        ConsentFlowHarness login = new ConsentFlowHarness(api, new ConsentFlowHarness.FakeSingleUseObjects(), "browser-1")
                .request("consent_request_id", ConsentPsuTest.REQUEST_ID);
        when(api.getOidcConsent(ConsentPsuTest.CONSENT_ID))
                .thenReturn(ConsentPsuTest.consent(ConsentFlowHarness.PROVIDER, ConsentPsuTest.USER_ID));
        UserModel psu = ConsentPsuTest.user("f:obp-component:" + ConsentPsuTest.USER_ID);
        when(login.users.getUserByUsername(login.realm, "felixsmith")).thenReturn(psu);

        login.authenticator.authenticate(login.context);
        login.returnFromPortal("ACCEPTED", ConsentPsuTest.CONSENT_ID);
        login.authenticator.action(login.context);

        verify(login.context).success();
        assertEquals(ConsentPsuTest.CONSENT_ID, login.clientNotes.get(ObpConsentAuthenticator.NOTE_CONSENT_ID));
        assertFalse(login.userSessionNotes.containsKey(ObpConsentAuthenticator.NOTE_CONSENT_ID));
    }
}

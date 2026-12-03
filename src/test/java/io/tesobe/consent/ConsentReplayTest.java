package io.tesobe.consent;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.tesobe.providers.OBPApiClient;
import org.junit.jupiter.api.Test;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.models.UserModel;

/**
 * An approval counts only for the login that sent the PSU to Portal. Someone who knows the id of a consent that
 * is already approved (the TPP, for example) must not be able to start a login of their own, skip Portal, call
 * the callback with consent_status=ACCEPTED and be logged in as the PSU.
 */
class ConsentReplayTest {

    static final String UK_CONSENT_ID = "4e9a8f6e-1b2c-4d3e-9f40-5a6b7c8d9e0f";
    static final String NO_PSU_YET =
            "{\"code\":400,\"message\":\"OBP-20057: User not found by userId. Current USER_ID(null) \"}";

    private final OBPApiClient api = mock(OBPApiClient.class);
    private final ConsentFlowHarness.FakeSingleUseObjects keycloak = new ConsentFlowHarness.FakeSingleUseObjects();
    private final UserModel psu = ConsentPsuTest.user("f:obp-component:" + ConsentPsuTest.USER_ID);

    private ConsentFlowHarness ukLogin(String browser) {
        ConsentFlowHarness login = new ConsentFlowHarness(api, keycloak, browser).request("consent_id", UK_CONSENT_ID);
        when(login.users.getUserByUsername(login.realm, "felixsmith")).thenReturn(psu);
        return login;
    }

    private ConsentFlowHarness obpLogin(String browser) {
        ConsentFlowHarness login = new ConsentFlowHarness(api, keycloak, browser)
                .request("consent_request_id", ConsentPsuTest.REQUEST_ID);
        when(login.users.getUserByUsername(login.realm, "felixsmith")).thenReturn(psu);
        return login;
    }

    private static ObjectNode ukConsent(String status, String clientId) {
        ObjectNode consent = ConsentPsuTest.consent(ConsentFlowHarness.PROVIDER, ConsentPsuTest.USER_ID);
        consent.put("consent_id", UK_CONSENT_ID);
        consent.remove("consent_request_id");
        consent.put("status", status);
        consent.put("client_id", clientId);
        return consent;
    }

    private void obpApiHasUkConsent(String status, String clientId) {
        ObjectNode consent = ukConsent(status, clientId);
        when(api.fetchOidcConsent(UK_CONSENT_ID)).thenReturn(new OBPApiClient.OidcConsentAnswer(200, consent.toString()));
        when(api.getOidcConsent(UK_CONSENT_ID)).thenReturn(consent);
    }

    private static void finish(ConsentFlowHarness login, String consentId) {
        login.returnFromPortal("ACCEPTED", consentId);
        login.authenticator.action(login.context);
    }

    // ---- UK: the consent must still be waiting for the PSU when the login starts ----

    @Test
    void aUkConsentThatIsAlreadyAuthorisedCannotStartALogin() {
        obpApiHasUkConsent("AUTHORISED", ConsentFlowHarness.CLIENT_ID);
        ConsentFlowHarness attacker = ukLogin("attacker-browser");

        attacker.authenticator.authenticate(attacker.context);
        verify(attacker.context).failure(AuthenticationFlowError.ACCESS_DENIED);
        verify(attacker.context, never()).challenge(any());
    }

    @Test
    void aUkConsentOfAnotherClientCannotStartALogin() {
        obpApiHasUkConsent("AWAITINGAUTHORISATION", "another-client");
        ConsentFlowHarness login = ukLogin("browser-1");

        login.authenticator.authenticate(login.context);

        verify(login.context).failure(AuthenticationFlowError.ACCESS_DENIED);
        verify(login.context, never()).challenge(any());
    }

    @Test
    void aUkConsentOBPApiCannotFindCannotStartALogin() {
        when(api.fetchOidcConsent(UK_CONSENT_ID)).thenReturn(new OBPApiClient.OidcConsentAnswer(404,
                "{\"code\":404,\"message\":\"OBP-35001: Consent not found by CONSENT_ID. \"}"));
        ConsentFlowHarness login = ukLogin("browser-1");

        login.authenticator.authenticate(login.context);

        verify(login.context).failure(AuthenticationFlowError.ACCESS_DENIED);
        verify(login.context, never()).challenge(any());
    }

    @Test
    void aUkConsentWaitingForThePsuLogsInOnceThePsuAuthorisesIt() {
        // A UK consent the TPP made with client credentials names no PSU yet, so OBP-API answers OBP-20057.
        when(api.fetchOidcConsent(UK_CONSENT_ID)).thenReturn(new OBPApiClient.OidcConsentAnswer(400, NO_PSU_YET));
        ConsentFlowHarness login = ukLogin("browser-1");

        login.authenticator.authenticate(login.context);
        verify(login.context).challenge(any());

        when(api.getOidcConsent(UK_CONSENT_ID)).thenReturn(ukConsent("AUTHORISED", ConsentFlowHarness.CLIENT_ID));
        finish(login, null);
        verify(login.context).setUser(psu);
        verify(login.context).success();
    }

    @Test
    void aUkConsentAwaitingAuthorisationLogsInOnceThePsuAuthorisesIt() {
        obpApiHasUkConsent("AWAITINGAUTHORISATION", ConsentFlowHarness.CLIENT_ID);
        ConsentFlowHarness login = ukLogin("browser-1");

        login.authenticator.authenticate(login.context);
        verify(login.context).challenge(any());

        when(api.getOidcConsent(UK_CONSENT_ID)).thenReturn(ukConsent("AUTHORISED", ConsentFlowHarness.CLIENT_ID));
        finish(login, null);
        verify(login.context).success();
    }

    @Test
    void aUkConsentLogsInOnlyOnceEvenWhenTwoLoginsStartedWhileItWasWaiting() {
        when(api.fetchOidcConsent(UK_CONSENT_ID)).thenReturn(new OBPApiClient.OidcConsentAnswer(400, NO_PSU_YET));
        ConsentFlowHarness psuLogin = ukLogin("psu-browser");
        ConsentFlowHarness attacker = ukLogin("attacker-browser");
        psuLogin.authenticator.authenticate(psuLogin.context);
        attacker.authenticator.authenticate(attacker.context);

        when(api.getOidcConsent(UK_CONSENT_ID)).thenReturn(ukConsent("AUTHORISED", ConsentFlowHarness.CLIENT_ID));
        finish(psuLogin, null);
        finish(attacker, null);

        verify(psuLogin.context).success();
        verify(attacker.context, never()).success();
        verify(attacker.context).failure(AuthenticationFlowError.ACCESS_DENIED);
    }

    // ---- OBP and VRP: a consent request starts an approval in one browser, and a consent logs in once ----

    @Test
    void aConsentRequestAlreadyStartedInAnotherBrowserCannotStartALogin() {
        ConsentFlowHarness psuLogin = obpLogin("psu-browser");
        ConsentFlowHarness attacker = obpLogin("attacker-browser");

        psuLogin.authenticator.authenticate(psuLogin.context);
        attacker.authenticator.authenticate(attacker.context);

        verify(psuLogin.context).challenge(any());
        verify(attacker.context).failure(AuthenticationFlowError.ACCESS_DENIED);
        verify(attacker.context, never()).challenge(any());
    }

    @Test
    void theSameBrowserCanStartTheConsentRequestAgain() {
        ConsentFlowHarness first = obpLogin("psu-browser");
        ConsentFlowHarness again = obpLogin("psu-browser");

        first.authenticator.authenticate(first.context);
        again.authenticator.authenticate(again.context);

        verify(first.context).challenge(any());
        verify(again.context).challenge(any());
    }

    @Test
    void aConsentThatAlreadyLoggedInCannotLogInAgain() {
        when(api.getOidcConsent(ConsentPsuTest.CONSENT_ID))
                .thenReturn(ConsentPsuTest.consent(ConsentFlowHarness.PROVIDER, ConsentPsuTest.USER_ID));
        ConsentFlowHarness first = obpLogin("psu-browser");
        first.authenticator.authenticate(first.context);
        finish(first, ConsentPsuTest.CONSENT_ID);
        verify(first.context).success();

        ConsentFlowHarness replay = obpLogin("psu-browser");
        replay.authenticator.authenticate(replay.context);
        finish(replay, ConsentPsuTest.CONSENT_ID);

        verify(replay.context, never()).success();
        verify(replay.context).failure(AuthenticationFlowError.ACCESS_DENIED);
    }

    @Test
    void aRefusedCallbackDoesNotUseUpTheConsent() {
        when(api.getOidcConsent(ConsentPsuTest.CONSENT_ID))
                .thenReturn(ConsentPsuTest.consent(ConsentFlowHarness.PROVIDER, ConsentPsuTest.USER_ID));
        ConsentFlowHarness login = obpLogin("psu-browser");
        login.authenticator.authenticate(login.context);
        login.returnFromPortal("REJECTED", ConsentPsuTest.CONSENT_ID);
        login.authenticator.action(login.context);
        verify(login.context, times(1)).failure(AuthenticationFlowError.ACCESS_DENIED);

        ConsentFlowHarness retry = obpLogin("psu-browser");
        retry.authenticator.authenticate(retry.context);
        finish(retry, ConsentPsuTest.CONSENT_ID);
        verify(retry.context).success();
    }
}

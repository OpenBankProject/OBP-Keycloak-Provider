package io.tesobe.consent;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.tesobe.providers.OBPApiClient;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakUriInfo;
import org.keycloak.models.RealmModel;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.models.UserProvider;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;

/**
 * One browser's login through the consent authenticator, with Keycloak and OBP-API replaced by mocks.
 * Several harnesses can share one {@link FakeSingleUseObjects}, the way browsers share one Keycloak.
 */
class ConsentFlowHarness {

    static final String CLIENT_ID = "tpp-client";
    static final String PROVIDER = "http://obp-provider.example";
    static final String ISSUER = "https://kc.example/realms/obp";
    static final String ACTION_URL =
            ISSUER + "/login-actions/authenticate?session_code=abc&execution=e1&client_id=" + CLIENT_ID + "&tab_id=t1";

    final OBPApiClient api;
    final FakeSingleUseObjects store;
    final Map<String, String> clientNotes = new HashMap<>();
    final Map<String, String> authNotes = new HashMap<>();
    final Map<String, String> userSessionNotes = new HashMap<>();
    final MultivaluedHashMap<String, String> query = new MultivaluedHashMap<>();
    final AuthenticationFlowContext context = mock(AuthenticationFlowContext.class);
    final AuthenticationSessionModel authSession = mock(AuthenticationSessionModel.class);
    final KeycloakSession session = mock(KeycloakSession.class);
    final RealmModel realm = mock(RealmModel.class);
    final UserProvider users = mock(UserProvider.class);
    final ObpConsentAuthenticator authenticator;

    ConsentFlowHarness(OBPApiClient api, FakeSingleUseObjects store, String browser) {
        this.api = api;
        this.store = store;
        this.authenticator = new ObpConsentAuthenticator(() -> api, () -> PROVIDER, () -> "http://portal.example");

        ClientModel client = mock(ClientModel.class);
        when(client.getClientId()).thenReturn(CLIENT_ID);
        RootAuthenticationSessionModel root = mock(RootAuthenticationSessionModel.class);
        when(root.getId()).thenReturn(browser);
        when(authSession.getClient()).thenReturn(client);
        when(authSession.getParentSession()).thenReturn(root);
        when(authSession.getClientNote(anyString())).thenAnswer(i -> clientNotes.get(i.<String>getArgument(0)));
        doAnswer(i -> clientNotes.put(i.getArgument(0), i.getArgument(1))).when(authSession).setClientNote(anyString(), anyString());
        when(authSession.getClientNotes()).thenReturn(clientNotes);
        when(authSession.getAuthNote(anyString())).thenAnswer(i -> authNotes.get(i.<String>getArgument(0)));
        doAnswer(i -> authNotes.put(i.getArgument(0), i.getArgument(1))).when(authSession).setAuthNote(anyString(), anyString());
        doAnswer(i -> authNotes.remove(i.<String>getArgument(0))).when(authSession).removeAuthNote(anyString());
        doAnswer(i -> userSessionNotes.put(i.getArgument(0), i.getArgument(1))).when(authSession).setUserSessionNote(anyString(), anyString());
        when(authSession.getUserSessionNotes()).thenReturn(userSessionNotes);

        KeycloakUriInfo uri = mock(KeycloakUriInfo.class);
        when(uri.getBaseUri()).thenReturn(URI.create("https://kc.example/"));
        KeycloakContext keycloakContext = mock(KeycloakContext.class);
        when(keycloakContext.getUri()).thenReturn(uri);
        when(session.getContext()).thenReturn(keycloakContext);
        when(session.singleUseObjects()).thenReturn(store);
        when(session.users()).thenReturn(users);
        when(realm.getName()).thenReturn("obp");

        UriInfo uriInfo = mock(UriInfo.class);
        when(uriInfo.getQueryParameters()).thenReturn(query);
        when(context.getAuthenticationSession()).thenReturn(authSession);
        when(context.getSession()).thenReturn(session);
        when(context.getRealm()).thenReturn(realm);
        when(context.getUriInfo()).thenReturn(uriInfo);
        when(context.generateAccessCode()).thenReturn("abc");
        when(context.getActionUrl(any())).thenReturn(URI.create(ACTION_URL));
    }

    /** The TPP's authorization request: consent_id for UK, consent_request_id for OBP and VRP. */
    ConsentFlowHarness request(String param, String value) {
        clientNotes.put("client_request_param_" + param, value);
        return this;
    }

    String challenge() {
        return authNotes.get(ObpConsentAuthenticator.NOTE_CHALLENGE);
    }

    /** What the browser brings back from Portal to the flow's action URL. */
    void returnFromPortal(String status, String consentId) {
        query.clear();
        query.putSingle("challenge", challenge());
        if (status != null) query.putSingle("consent_status", status);
        if (consentId != null) query.putSingle("consent_id", consentId);
    }

    /** Keycloak's single-use object store, kept in memory. */
    static class FakeSingleUseObjects implements SingleUseObjectProvider {
        final Map<String, Map<String, String>> entries = new HashMap<>();

        @Override
        public void put(String key, long lifespanSeconds, Map<String, String> notes) {
            entries.put(key, notes == null ? new HashMap<>() : new HashMap<>(notes));
        }

        @Override
        public Map<String, String> get(String key) {
            return entries.get(key);
        }

        @Override
        public Map<String, String> remove(String key) {
            return entries.remove(key);
        }

        @Override
        public boolean replace(String key, Map<String, String> notes) {
            if (!entries.containsKey(key)) return false;
            entries.put(key, new HashMap<>(notes));
            return true;
        }

        @Override
        public boolean putIfAbsent(String key, long lifespanInSeconds) {
            if (entries.containsKey(key)) return false;
            entries.put(key, new HashMap<>());
            return true;
        }

        @Override
        public boolean contains(String key) {
            return entries.containsKey(key);
        }

        @Override
        public void close() {
        }
    }

    static String location(Response response) {
        return response.getLocation().toString();
    }
}

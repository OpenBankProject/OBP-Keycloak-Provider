package io.tesobe.consent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.keycloak.models.AuthenticatedClientSessionModel;
import org.keycloak.models.ClientSessionContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.representations.AccessToken;

class ObpConsentIdMapperTest {

    private static ProtocolMapperModel mapperModel() {
        ProtocolMapperModel model = new ProtocolMapperModel();
        Map<String, String> config = new HashMap<>();
        config.put("access.token.claim", "true");
        config.put("id.token.claim", "true");
        model.setConfig(config);
        return model;
    }

    private static AccessToken token(String clientNote, String userSessionNote) {
        AuthenticatedClientSessionModel clientSession = mock(AuthenticatedClientSessionModel.class);
        when(clientSession.getNote(ObpConsentAuthenticator.NOTE_CONSENT_ID)).thenReturn(clientNote);
        ClientSessionContext context = mock(ClientSessionContext.class);
        when(context.getClientSession()).thenReturn(clientSession);
        UserSessionModel userSession = mock(UserSessionModel.class);
        when(userSession.getNote(ObpConsentAuthenticator.NOTE_CONSENT_ID)).thenReturn(userSessionNote);
        return new ObpConsentIdMapper().transformAccessToken(new AccessToken(), mapperModel(),
                mock(KeycloakSession.class, RETURNS_DEEP_STUBS), userSession, context);
    }

    @Test
    void theClaimComesFromThisClientsSession() {
        assertEquals("9d429899-24f5-42c8-8565-943ffa6a7945",
                token("9d429899-24f5-42c8-8565-943ffa6a7945", null).getOtherClaims().get("consent_id"));
    }

    @Test
    void aConsentIdLeftInTheSharedUserSessionIsNotUsed() {
        assertFalse(token(null, "an-old-consent-id").getOtherClaims().containsKey("consent_id"));
    }
}

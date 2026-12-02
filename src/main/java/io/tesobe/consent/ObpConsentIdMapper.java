package io.tesobe.consent;

import java.util.ArrayList;
import java.util.List;
import org.keycloak.models.ClientSessionContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.protocol.oidc.mappers.AbstractOIDCProtocolMapper;
import org.keycloak.protocol.oidc.mappers.OIDCAccessTokenMapper;
import org.keycloak.protocol.oidc.mappers.OIDCAttributeMapperHelper;
import org.keycloak.protocol.oidc.mappers.OIDCIDTokenMapper;
import org.keycloak.protocol.oidc.mappers.UserInfoTokenMapper;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.representations.IDToken;

/**
 * Puts the consent the PSU approved in the consent_id claim, the way OBP-OIDC does.
 *
 * {@link ObpConsentAuthenticator} keeps the consent id in the session of the client that asked for the consent.
 * Keycloak's own "User session note" mapper cannot read it there, so add this mapper to that client (or to a
 * client scope it uses) instead. A client that did not ask for a consent gets no consent_id claim.
 */
public class ObpConsentIdMapper extends AbstractOIDCProtocolMapper
        implements OIDCAccessTokenMapper, OIDCIDTokenMapper, UserInfoTokenMapper {

    public static final String ID = "obp-consent-id-mapper";
    public static final String CLAIM = "consent_id";

    private static final List<ProviderConfigProperty> CONFIG = new ArrayList<>();

    static {
        OIDCAttributeMapperHelper.addIncludeInTokensConfig(CONFIG, ObpConsentIdMapper.class);
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getDisplayCategory() {
        return TOKEN_MAPPER_CATEGORY;
    }

    @Override
    public String getDisplayType() {
        return "OBP consent id";
    }

    @Override
    public String getHelpText() {
        return "Adds the consent_id claim: the consent the PSU approved on OBP Portal for this client.";
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return CONFIG;
    }

    @Override
    protected void setClaim(IDToken token, ProtocolMapperModel mappingModel, UserSessionModel userSession,
                            KeycloakSession keycloakSession, ClientSessionContext clientSessionCtx) {
        if (clientSessionCtx == null || clientSessionCtx.getClientSession() == null) return;
        String consentId = clientSessionCtx.getClientSession().getNote(ObpConsentAuthenticator.NOTE_CONSENT_ID);
        if (consentId != null && !consentId.isBlank()) {
            token.getOtherClaims().put(CLAIM, consentId);
        }
    }
}

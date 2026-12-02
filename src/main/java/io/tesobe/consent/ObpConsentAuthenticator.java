package io.tesobe.consent;

import com.fasterxml.jackson.databind.JsonNode;
import io.tesobe.config.OBPApiConfig;
import io.tesobe.providers.OBPApiClient;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;
import org.jboss.logging.Logger;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.Authenticator;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.services.Urls;
import org.keycloak.sessions.AuthenticationSessionModel;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Sends the PSU to OBP Portal to approve the consent named in the authorization request, the way
 * OBP-OIDC does, and finishes the login as the PSU who approved it.
 *
 * Runs only when the request carries consent_id (UK, the consent already exists) or
 * consent_request_id (OBP and VRP, the PSU's approval creates the consent) -- otherwise it steps
 * aside and the next alternative (the usual login form) runs. Portal is told to come back to
 * {issuer}/consent-callback?challenge=..., the one return address it trusts for a provider;
 * {@link ConsentCallbackResourceProviderFactory} serves that path and forwards the browser to this
 * flow's action URL. Nothing that comes back through the browser is trusted: the consent is read
 * from OBP-API, which must say it is AUTHORISED and lodged by this client, and the PSU is the user
 * OBP-API names on it.
 */
public class ObpConsentAuthenticator implements Authenticator {

    private static final Logger log = Logger.getLogger(ObpConsentAuthenticator.class);

    static final String CHALLENGE_KEY_PREFIX = "obp-consent-challenge:";
    static final String NOTE_CHALLENGE = "obp_consent_challenge";
    static final String NOTE_CONSENT_ID = "consent_id";
    static final String NOTE_CONSENT_REQUEST_ID = "obp_consent_request_id";
    private static final long CHALLENGE_LIFESPAN_SECONDS = 600;

    private static OBPApiClient obpApiClient;

    private static synchronized OBPApiClient obpApi() {
        if (obpApiClient == null) {
            obpApiClient = new OBPApiClient(OBPApiConfig.getInstance());
        }
        return obpApiClient;
    }

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        AuthenticationSessionModel authSession = context.getAuthenticationSession();
        String consentId = authSession.getClientNote("client_request_param_consent_id");
        String consentRequestId = authSession.getClientNote("client_request_param_consent_request_id");
        boolean ukConsent = consentId != null && !consentId.isBlank() && !"None".equals(consentId);
        boolean consentRequest = consentRequestId != null && !consentRequestId.isBlank();
        if (!ukConsent && !consentRequest) {
            context.attempted();
            return;
        }
        String bankId = Objects.toString(authSession.getClientNote("client_request_param_bank_id"), "");

        String challenge = UUID.randomUUID().toString();
        authSession.setAuthNote(NOTE_CHALLENGE, challenge);
        Map<String, String> stored = new HashMap<>();
        stored.put("actionUrl", context.getActionUrl(context.generateAccessCode()).toString());
        context.getSession().singleUseObjects().put(CHALLENGE_KEY_PREFIX + challenge, CHALLENGE_LIFESPAN_SECONDS, stored);

        String returnUrl = issuer(context.getSession(), context.getRealm()) + "/consent-callback?challenge=" + challenge;
        UriBuilder portalUrl = UriBuilder.fromUri(portalBaseUrl()).path("login/keycloak");
        if (ukConsent) {
            // The UK consent exists already; Portal authorises it.
            portalUrl.queryParam("consent_id", consentId).queryParam("api_standard", "UKOpenBanking");
            log.infof("Sending the PSU to Portal to approve consent %s", consentId);
        } else {
            // OBP and VRP: the consent request exists; Portal creates the consent when the PSU approves it.
            authSession.setAuthNote(NOTE_CONSENT_REQUEST_ID, consentRequestId);
            portalUrl.queryParam("consent_request_id", consentRequestId);
            log.infof("Sending the PSU to Portal to answer consent request %s", consentRequestId);
        }
        URI portal = portalUrl.queryParam("bank_id", bankId).queryParam("oidc_return_url", returnUrl).build();
        context.challenge(Response.seeOther(portal).build());
    }

    @Override
    public void action(AuthenticationFlowContext context) {
        AuthenticationSessionModel authSession = context.getAuthenticationSession();
        MultivaluedMap<String, String> params = context.getUriInfo().getQueryParameters();
        String consentRequestId = authSession.getAuthNote(NOTE_CONSENT_REQUEST_ID);
        // UK: the consent the TPP named. OBP / VRP: the consent Portal reports it made from the request,
        // which is only believed after OBP-API says it came from that request.
        String requested = consentRequestId == null
                ? authSession.getClientNote("client_request_param_consent_id")
                : params.getFirst("consent_id");
        String challenge = params.getFirst("challenge");
        String status = params.getFirst("consent_status");

        if (challenge == null || !challenge.equals(authSession.getAuthNote(NOTE_CHALLENGE))) {
            refuse(context, "the consent callback does not belong to this login");
            return;
        }
        authSession.removeAuthNote(NOTE_CHALLENGE);
        if (requested == null || requested.isBlank()) {
            refuse(context, "the consent callback names no consent");
            return;
        }
        if (!"ACCEPTED".equals(status)) {
            refuse(context, "the PSU did not approve the consent (" + status + ")");
            return;
        }

        JsonNode consent = obpApi().getOidcConsent(requested);
        if (consent == null) {
            refuse(context, "the consent cannot be read from OBP-API");
            return;
        }
        String clientId = context.getAuthenticationSession().getClient().getClientId();
        String issuer = issuer(context.getSession(), context.getRealm());
        boolean ownClient = clientId.equals(text(consent, "client_id"))
                || (clientId.equals(text(consent, "consumer_azp")) && issuer.equals(text(consent, "consumer_iss")));
        if (!ownClient) {
            refuse(context, "the consent was not lodged by client " + clientId);
            return;
        }
        if (consentRequestId != null && !consentRequestId.equals(text(consent, "consent_request_id"))) {
            refuse(context, "the consent did not come from consent request " + consentRequestId);
            return;
        }
        String consentStatus = text(consent, "status");
        boolean approved = consentRequestId == null
                ? "AUTHORISED".equalsIgnoreCase(consentStatus)
                : "ACCEPTED".equalsIgnoreCase(consentStatus) || "AUTHORISED".equalsIgnoreCase(consentStatus);
        if (!approved) {
            refuse(context, "the consent is " + consentStatus);
            return;
        }
        String username = text(consent, "username");
        UserModel user = username == null ? null
                : context.getSession().users().getUserByUsername(context.getRealm(), username);
        if (user == null) {
            refuse(context, "the PSU named on the consent is not a user of this realm");
            return;
        }
        context.setUser(user);
        authSession.setUserSessionNote(NOTE_CONSENT_ID, requested);
        log.infof("Consent %s approved by %s", requested, username);
        context.success();
    }

    private static void refuse(AuthenticationFlowContext context, String reason) {
        log.warnf("Consent approval refused: %s", reason);
        context.failure(AuthenticationFlowError.ACCESS_DENIED);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    static String issuer(KeycloakSession session, RealmModel realm) {
        return Urls.realmIssuer(session.getContext().getUri().getBaseUri(), realm.getName());
    }

    private static String portalBaseUrl() {
        String url = System.getenv("OBP_PORTAL_URL");
        return url == null || url.isBlank() ? "http://localhost:5174" : url;
    }

    @Override
    public boolean requiresUser() {
        return false;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return true;
    }

    @Override
    public void setRequiredActions(KeycloakSession session, RealmModel realm, UserModel user) {
    }

    @Override
    public void close() {
    }
}

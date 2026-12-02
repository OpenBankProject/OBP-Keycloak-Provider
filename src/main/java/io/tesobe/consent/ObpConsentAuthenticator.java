package io.tesobe.consent;

import com.fasterxml.jackson.databind.JsonNode;
import io.tesobe.config.OBPApiConfig;
import io.tesobe.providers.OBPApiClient;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.Authenticator;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.services.Urls;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.storage.StorageId;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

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
    private static final Pattern PLAIN_ID = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    private static OBPApiClient sharedClient;

    private static synchronized OBPApiClient sharedClient() {
        if (sharedClient == null) {
            sharedClient = new OBPApiClient(OBPApiConfig.getInstance());
        }
        return sharedClient;
    }

    private final Supplier<OBPApiClient> obpApi;
    private final Supplier<String> authUserProvider;
    private final Supplier<String> portalBaseUrl;

    public ObpConsentAuthenticator() {
        this(ObpConsentAuthenticator::sharedClient,
                () -> OBPApiConfig.getInstance().getAuthUserProvider(),
                ObpConsentAuthenticator::portalBaseUrlFromEnvironment);
    }

    /** Lets tests give the authenticator its OBP-API client, OBP_AUTHUSER_PROVIDER and Portal address. */
    ObpConsentAuthenticator(Supplier<OBPApiClient> obpApi, Supplier<String> authUserProvider,
                            Supplier<String> portalBaseUrl) {
        this.obpApi = obpApi;
        this.authUserProvider = authUserProvider;
        this.portalBaseUrl = portalBaseUrl;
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
        if (!isPlainId(ukConsent ? consentId : consentRequestId)) {
            refuse(context, "the consent id or consent request id has characters an OBP id never has");
            return;
        }
        String bankId = Objects.toString(authSession.getClientNote("client_request_param_bank_id"), "");

        String challenge = UUID.randomUUID().toString();
        authSession.setAuthNote(NOTE_CHALLENGE, challenge);
        Map<String, String> stored = new HashMap<>();
        stored.put("actionUrl", context.getActionUrl(context.generateAccessCode()).toString());
        context.getSession().singleUseObjects().put(CHALLENGE_KEY_PREFIX + challenge, CHALLENGE_LIFESPAN_SECONDS, stored);

        String returnUrl = issuer(context.getSession(), context.getRealm()) + "/consent-callback?challenge=" + challenge;
        Map<String, String> query = new LinkedHashMap<>();
        if (ukConsent) {
            // The UK consent exists already; Portal authorises it.
            query.put("consent_id", consentId);
            query.put("api_standard", "UKOpenBanking");
            log.infof("Sending the PSU to Portal to approve consent %s", consentId);
        } else {
            // OBP and VRP: the consent request exists; Portal creates the consent when the PSU approves it.
            authSession.setAuthNote(NOTE_CONSENT_REQUEST_ID, consentRequestId);
            query.put("consent_request_id", consentRequestId);
            log.infof("Sending the PSU to Portal to answer consent request %s", consentRequestId);
        }
        query.put("bank_id", bankId);
        query.put("oidc_return_url", returnUrl);
        String portal = withQuery(portalBaseUrl.get().replaceAll("/+$", "") + "/login/keycloak", query);
        context.challenge(Response.seeOther(URI.create(portal)).build());
    }

    /**
     * Whether a consent id, consent request id or challenge has only the characters OBP ids have. OBP-API makes
     * these ids as UUIDs. Refusing anything else up front keeps a value such as "{x}" out of the URLs built here.
     */
    static boolean isPlainId(String value) {
        return value != null && PLAIN_ID.matcher(value).matches();
    }

    /**
     * Adds query parameters to a URL, each value percent-encoded. This does not use the JAX-RS UriBuilder, which
     * reads "{...}" in a value as a template and fails when nothing fills it in.
     */
    static String withQuery(String url, Map<String, String> params) {
        StringBuilder out = new StringBuilder(url);
        char separator = url.contains("?") ? '&' : '?';
        for (Map.Entry<String, String> param : params.entrySet()) {
            if (param.getValue() == null) continue;
            out.append(separator).append(encode(param.getKey())).append('=').append(encode(param.getValue()));
            separator = '&';
        }
        return out.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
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
        if (!isPlainId(requested)) {
            refuse(context, "the consent id has characters an OBP id never has");
            return;
        }
        if (!"ACCEPTED".equals(status)) {
            refuse(context, "the PSU did not approve the consent (" + status + ")");
            return;
        }

        JsonNode consent = obpApi.get().getOidcConsent(requested);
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
        String provider = text(consent, "provider");
        if (!Objects.equals(authUserProvider.get(), provider)) {
            refuse(context, "the PSU on the consent comes from provider " + provider
                    + ", not from OBP_AUTHUSER_PROVIDER");
            return;
        }
        UserModel user = findPsu(context, username, text(consent, "user_id"));
        if (user == null) {
            refuse(context, "the PSU named on the consent is not a user this provider federates");
            return;
        }
        context.setUser(user);
        authSession.setUserSessionNote(NOTE_CONSENT_ID, requested);
        log.infof("Consent %s approved by %s", requested, username);
        context.success();
    }

    /**
     * Finds the PSU OBP-API names on the consent. A username is unique only within one provider, and Keycloak
     * looks at its own local users before federated ones. So the user found by username must be a federated user
     * whose external id is the consent's user_id. This provider's federated users have the Keycloak id
     * "f:{component id}:{OBP user_id}".
     */
    private static UserModel findPsu(AuthenticationFlowContext context, String username, String userId) {
        if (username == null || userId == null || userId.isBlank()) return null;
        UserModel user = context.getSession().users().getUserByUsername(context.getRealm(), username);
        if (user == null || user.getId() == null) return null;
        if (StorageId.isLocalStorage(user.getId())) return null;
        return userId.equals(StorageId.externalId(user.getId())) ? user : null;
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

    private static String portalBaseUrlFromEnvironment() {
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

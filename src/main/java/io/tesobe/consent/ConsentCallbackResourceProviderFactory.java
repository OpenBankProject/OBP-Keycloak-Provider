package io.tesobe.consent;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.services.resource.RealmResourceProvider;
import org.keycloak.services.resource.RealmResourceProviderFactory;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Serves /realms/{realm}/consent-callback, where Portal sends the PSU back after approving a
 * consent. It only forwards the browser to the login flow that started the approval, found by the
 * single-use challenge; the flow itself decides whether the consent is good.
 */
public class ConsentCallbackResourceProviderFactory implements RealmResourceProviderFactory {

    public static final String ID = "consent-callback";

    /** Consent statuses are words such as ACCEPTED or REJECTED. */
    private static final Pattern CONSENT_STATUS = Pattern.compile("[A-Za-z_]{1,40}");

    @Override
    public RealmResourceProvider create(KeycloakSession session) {
        return new RealmResourceProvider() {
            @Override
            public Object getResource() {
                return new Callback(session);
            }

            @Override
            public void close() {
            }
        };
    }

    public static class Callback {
        private final KeycloakSession session;

        Callback(KeycloakSession session) {
            this.session = session;
        }

        @GET
        public Response callback(@QueryParam("challenge") String challenge,
                                 @QueryParam("consent_status") String consentStatus,
                                 @QueryParam("consent_id") String consentId) {
            // Portal and the browser fill in these values, so anything unusual is refused before it is used.
            boolean plain = ObpConsentAuthenticator.isPlainId(challenge)
                    && (consentStatus == null || CONSENT_STATUS.matcher(consentStatus).matches())
                    && (consentId == null || ObpConsentAuthenticator.isPlainId(consentId));
            if (!plain) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity("The consent callback has a value with unexpected characters").build();
            }
            Map<String, String> stored =
                    session.singleUseObjects().remove(ObpConsentAuthenticator.CHALLENGE_KEY_PREFIX + challenge);
            if (stored == null || stored.get("actionUrl") == null) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity("Unknown or expired consent challenge").build();
            }
            Map<String, String> answer = new LinkedHashMap<>();
            answer.put("challenge", challenge);
            answer.put("consent_status", consentStatus);
            answer.put("consent_id", consentId);
            String target = ObpConsentAuthenticator.withQuery(stored.get("actionUrl"), answer);
            return Response.seeOther(URI.create(target)).build();
        }
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public void init(Config.Scope config) {
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
    }

    @Override
    public void close() {
    }
}

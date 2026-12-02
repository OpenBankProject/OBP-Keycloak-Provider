package io.tesobe.consent;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.services.resource.RealmResourceProvider;
import org.keycloak.services.resource.RealmResourceProviderFactory;

import java.util.Map;

/**
 * Serves /realms/{realm}/consent-callback, where Portal sends the PSU back after approving a
 * consent. It only forwards the browser to the login flow that started the approval, found by the
 * single-use challenge; the flow itself decides whether the consent is good.
 */
public class ConsentCallbackResourceProviderFactory implements RealmResourceProviderFactory {

    public static final String ID = "consent-callback";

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
            Map<String, String> stored = challenge == null ? null
                    : session.singleUseObjects().remove(ObpConsentAuthenticator.CHALLENGE_KEY_PREFIX + challenge);
            if (stored == null || stored.get("actionUrl") == null) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity("Unknown or expired consent challenge").build();
            }
            UriBuilder target = UriBuilder.fromUri(stored.get("actionUrl")).queryParam("challenge", challenge);
            if (consentStatus != null) target.queryParam("consent_status", consentStatus);
            if (consentId != null) target.queryParam("consent_id", consentId);
            return Response.seeOther(target.build()).build();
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

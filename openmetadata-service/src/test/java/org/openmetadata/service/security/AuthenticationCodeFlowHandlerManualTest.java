package org.openmetadata.service.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.api.security.ClientType;
import org.openmetadata.schema.security.client.OidcClientConfig;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.pac4j.oidc.client.OidcClient;
import org.pac4j.oidc.config.OidcConfiguration;

class AuthenticationCodeFlowHandlerManualTest {

  @Test
  void validateConfig_manualMode_includesAuthorizationEndpointInProviderMetadata() {
    OidcClientConfig oidcConfig = new OidcClientConfig();
    oidcConfig.setDiscoveryMode(OidcClientConfig.DiscoveryMode.MANUAL);
    oidcConfig.setType("custom");
    oidcConfig.setId("test-client-id");
    oidcConfig.setSecret("test-client-secret");
    oidcConfig.setTenant("");
    oidcConfig.setIssuer("https://easiu-casdoor.dmetasoul.com");
    oidcConfig.setAuthorizationEndpoint(
        "https://easiu-casdoor.dmetasoul.com/login/oauth/authorize");
    oidcConfig.setTokenEndpoint("https://easiu-casdoor.dmetasoul.com/api/login/oauth/access_token");
    oidcConfig.setUserInfoEndpoint("https://easiu-casdoor.dmetasoul.com/api/userinfo");
    oidcConfig.setJwksUri("https://easiu-casdoor.dmetasoul.com/.well-known/jwks");
    oidcConfig.setCallbackUrl("http://localhost:8585/callback");
    oidcConfig.setServerUrl("http://localhost:8585");

    AuthenticationConfiguration authConfig = new AuthenticationConfiguration();
    authConfig.setProvider(AuthProvider.CUSTOM_OIDC);
    authConfig.setClientType(ClientType.CONFIDENTIAL);
    authConfig.setOidcConfiguration(oidcConfig);

    AuthorizerConfiguration authzConfig = new AuthorizerConfiguration();
    authzConfig.setPrincipalDomain("open-metadata.org");

    assertDoesNotThrow(() -> AuthenticationCodeFlowHandler.validateConfig(authConfig, authzConfig));
  }

  @Test
  void buildOidcClient_manualMode_loadsStaticProviderMetadata() throws Exception {
    OidcClientConfig oidcConfig = new OidcClientConfig();
    oidcConfig.setDiscoveryMode(OidcClientConfig.DiscoveryMode.MANUAL);
    oidcConfig.setType("custom-oidc");
    oidcConfig.setId("test-client-id");
    oidcConfig.setSecret("test-client-secret");
    oidcConfig.setIssuer("https://sso.example.com");
    oidcConfig.setAuthorizationEndpoint("https://sso.example.com/oauth2/authorize");
    oidcConfig.setTokenEndpoint("https://sso.example.com/oauth2/token");
    oidcConfig.setUserInfoEndpoint("https://sso.example.com/oauth2/userinfo");
    oidcConfig.setDisablePkce(true);
    oidcConfig.setResponseType("code");
    oidcConfig.setClientAuthenticationMethod(
        OidcClientConfig.ClientAuthenticationMethod.CLIENT_SECRET_POST);

    Method build =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod(
            "buildOidcClient", OidcClientConfig.class);
    build.setAccessible(true);
    OidcClient client = (OidcClient) build.invoke(null, oidcConfig);

    Method resolve =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod(
            "resolveProviderMetadata", OidcConfiguration.class);
    resolve.setAccessible(true);
    OIDCProviderMetadata metadata =
        (OIDCProviderMetadata) resolve.invoke(null, client.getConfiguration());

    assertNotNull(metadata);
    assertNotNull(metadata.getAuthorizationEndpointURI());
    assertNotNull(metadata.getTokenEndpointURI());
    assertNotNull(metadata.getTokenEndpointAuthMethods());
  }
}

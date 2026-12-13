package com.rebac.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.OAuthFlow;
import io.swagger.v3.oas.models.security.OAuthFlows;
import io.swagger.v3.oas.models.security.Scopes;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

/**
 * OpenAPI / Swagger UI configuration with Keycloak OAuth2 (Password flow)
 * and Bearer JWT security schemes so users can log in directly inside Swagger UI.
 */
@Configuration
public class OpenApiConfig {

    @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri:http://localhost:8443/realms/rebac-rag}")
    private String issuerUri;

    @Bean
    public OpenAPI rebacGatewayOpenAPI() {
        String tokenUrl = issuerUri + "/protocol/openid-connect/token";
        String authUrl = issuerUri + "/protocol/openid-connect/auth";

        return new OpenAPI()
                .info(new Info()
                        .title("ReBAC-Secured Enterprise RAG Gateway API")
                        .version("0.1.0")
                        .description(
                                "Authorize with Keycloak user credentials (e.g. alice/alice123 for admin, "
                                + "bob/bob123, charlie/charlie123, dave/dave123, eve/eve123) via 'keycloak' "
                                + "OAuth2 (client_id: rag-api) or paste a JWT into 'bearerAuth'."))
                .addSecurityItem(new SecurityRequirement().addList("keycloak"))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"))
                .components(new Components()
                        .addSecuritySchemes("keycloak", new SecurityScheme()
                                .type(SecurityScheme.Type.OAUTH2)
                                .description("Keycloak OAuth2 login (use client_id: rag-api, leave client_secret blank)")
                                .flows(new OAuthFlows()
                                        .password(new OAuthFlow()
                                                .tokenUrl(tokenUrl)
                                                .scopes(new Scopes()
                                                        .addString("openid", "OpenID Connect scope")))
                                        .authorizationCode(new OAuthFlow()
                                                .authorizationUrl(authUrl)
                                                .tokenUrl(tokenUrl)
                                                .scopes(new Scopes()
                                                        .addString("openid", "OpenID Connect scope")))))
                        .addSecuritySchemes("bearerAuth", new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("Paste a Keycloak JWT access_token")));
    }
}

package com.rebac.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import dev.openfga.sdk.api.client.OpenFgaClient;
import dev.openfga.sdk.api.configuration.ClientConfiguration;

/**
 * Configuration for the OpenFGA client used for ReBAC authorization decisions.
 *
 * <p>Creates a singleton {@link OpenFgaClient} bean configured with the OpenFGA
 * server URL and the store/model IDs from application properties.
 */
@Configuration
public class OpenFgaConfig {

    @Value("${openfga.api-url}")
    private String apiUrl;

    @Value("${openfga.store-id:}")
    private String storeId;

    @Value("${openfga.authorization-model-id:}")
    private String authorizationModelId;

    @Bean
    public OpenFgaClient openFgaClient() throws Exception {
        ClientConfiguration config = new ClientConfiguration()
                .apiUrl(apiUrl);

        if (storeId != null && !storeId.isBlank()) {
            config.storeId(storeId);
        }
        if (authorizationModelId != null && !authorizationModelId.isBlank()) {
            config.authorizationModelId(authorizationModelId);
        }

        return new OpenFgaClient(config);
    }
}

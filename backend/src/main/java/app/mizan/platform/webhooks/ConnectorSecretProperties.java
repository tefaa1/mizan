package app.mizan.platform.webhooks;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The data key that encrypts connector secrets ({@code app.connectors.*}).
 *
 * @param dataKey     base64 of 32 bytes (AES-256); the default in application.yaml is a dev-only placeholder
 * @param dataKeyId   the id stored with every secret this key encrypts ({@code connector.secret_key_id})
 * @param retiredKeys earlier keys by id, still accepted for decryption after a rotation
 */
@ConfigurationProperties("app.connectors")
public record ConnectorSecretProperties(String dataKey, @DefaultValue("dev-1") String dataKeyId,
        Map<String, String> retiredKeys) {

    public ConnectorSecretProperties {
        retiredKeys = retiredKeys == null ? Map.of() : Map.copyOf(retiredKeys);
    }
}

package com.bf.auth.config;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "bf.service-trust.tls.enabled", havingValue = "true")
public class AccessVerificationTlsConfig {

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> accessVerificationConnector(
            @Value("${bf.service-trust.tls.certificate}") String certificateFile,
            @Value("${bf.service-trust.tls.private-key}") String privateKeyFile) {
        return factory -> {
            Connector connector = new Connector(Http11NioProtocol.class.getName());
            connector.setPort(8443);
            connector.setScheme("https");
            connector.setSecure(true);

            SSLHostConfig host = new SSLHostConfig();
            SSLHostConfigCertificate certificate =
                    new SSLHostConfigCertificate(host, SSLHostConfigCertificate.Type.RSA);
            certificate.setCertificateFile(certificateFile);
            certificate.setCertificateKeyFile(privateKeyFile);
            host.addCertificate(certificate);

            Http11NioProtocol protocol = (Http11NioProtocol) connector.getProtocolHandler();
            protocol.setSSLEnabled(true);
            protocol.addSslHostConfig(host);
            factory.addAdditionalConnectors(connector);
        };
    }
}

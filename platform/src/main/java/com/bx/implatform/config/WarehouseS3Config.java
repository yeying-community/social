package com.bx.implatform.config;

import com.bx.implatform.config.props.WarehouseProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

import java.net.URI;
import java.time.Duration;
import java.util.Set;

@Configuration
public class WarehouseS3Config {
    @Bean
    public S3Client warehouseClient(WarehouseProperties props) {
        URI endpoint = URI.create(props.getEndpoint());
        boolean httpLoopback = "http".equals(endpoint.getScheme())
            && ("127.0.0.1".equals(endpoint.getHost()) || "localhost".equals(endpoint.getHost()));
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getQuery() != null
            || endpoint.getFragment() != null || (!"https".equals(endpoint.getScheme()) && !httpLoopback)) {
            throw new IllegalArgumentException("Invalid Warehouse S3 endpoint");
        }
        if (!Set.of("apps", "services", "personal").contains(props.getBucket())
            || !props.getPrefix().matches("[a-zA-Z0-9_-]+(/[a-zA-Z0-9_-]+)*")) {
            throw new IllegalArgumentException("Invalid Warehouse bucket or attachment prefix");
        }
        return S3Client.builder()
            .endpointOverride(endpoint)
            .region(Region.of(props.getRegion()))
            .credentialsProvider(() -> {
                if (props.getAccessKey() == null || props.getAccessKey().isBlank()
                    || props.getSecretKey() == null || props.getSecretKey().isBlank()) {
                    throw SdkClientException.create("Missing Warehouse S3 attachment credentials");
                }
                return AwsBasicCredentials.create(props.getAccessKey(), props.getSecretKey());
            })
            .serviceConfiguration(S3Configuration.builder()
                .pathStyleAccessEnabled(true).chunkedEncodingEnabled(false).build())
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .overrideConfiguration(c -> c.apiCallAttemptTimeout(Duration.ofSeconds(30))
                .apiCallTimeout(Duration.ofSeconds(90)))
            .build();
    }
}

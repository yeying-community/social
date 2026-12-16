package com.bx.implatform.config.props;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "warehouse")
public class WarehouseProperties {
    private String endpoint = "https://s3.tidukongjian.com";
    private String region = "us-east-1";
    private String bucket = "services";
    private String prefix = "social/attachments";
    private String accessKey;
    private String secretKey;
    private String publicApiUrl;
    private int expireIn = 180;
}

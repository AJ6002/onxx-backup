package com.iconnex.edge.configuration;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "wp500.aws")
@Data
public class AwsProperties {
    private S3 s3 = new S3();

    @Data
    public static class S3 {
        private String bucket;
        private String region = "ap-south-1";
    }
}

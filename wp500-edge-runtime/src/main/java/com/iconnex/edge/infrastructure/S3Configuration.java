package com.iconnex.edge.infrastructure;

import com.iconnex.edge.configuration.AwsProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

@Configuration
public class S3Configuration {

    @Bean
    public S3Client s3Client(AwsProperties awsProperties) {
        String regionStr = awsProperties.getS3().getRegion();
        return S3Client.builder()
                .region(Region.of(regionStr))
                .build();
    }
}

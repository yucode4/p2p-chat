package io.p2pchat.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("p2p")
public record P2pProperties(
        @DefaultValue("") String nodeName,
        @DefaultValue("") String advertiseUrl,
        @DefaultValue List<String> seeds,
        @DefaultValue("50") int maxMembers,
        @DefaultValue("10s") Duration gossipInterval,
        @DefaultValue("3") int gossipFanout,
        @DefaultValue("1h") Duration descriptorRefresh,
        @DefaultValue("7d") Duration peerExpiry,
        @DefaultValue("2s") Duration deliveryPollInterval,
        @DefaultValue("2s") Duration retryInitialBackoff,
        @DefaultValue("5m") Duration retryMaxBackoff,
        @DefaultValue("24h") Duration messageMaxAge,
        @DefaultValue("2000") int maxMessageLength,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout,
        @DefaultValue("12h") Duration sessionTtl) {
}

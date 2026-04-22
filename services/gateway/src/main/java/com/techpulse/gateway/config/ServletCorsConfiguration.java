package com.techpulse.gateway.config;

import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

@Configuration
public class ServletCorsConfiguration {

  @Bean
  CorsFilter corsFilter(
      @Value("${techpulse.frontend.allowed-origin-patterns:http://localhost:*,http://127.0.0.1:*}")
          String allowedOriginPatternsCsv,
      @Value("${techpulse.browser.allowed-origin-patterns}") String browserAllowedOriginPatternsCsv) {
    CorsConfiguration frontendConfiguration = new CorsConfiguration();
    frontendConfiguration.setAllowCredentials(true);
    frontendConfiguration.setAllowedOriginPatterns(parsePatterns(allowedOriginPatternsCsv));
    frontendConfiguration.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
    frontendConfiguration.setAllowedHeaders(List.of("*"));
    frontendConfiguration.setExposedHeaders(List.of("Content-Type"));

    CorsConfiguration browserConfiguration = new CorsConfiguration(frontendConfiguration);
    browserConfiguration.setAllowedOriginPatterns(
        mergePatterns(
            parsePatterns(allowedOriginPatternsCsv), parsePatterns(browserAllowedOriginPatternsCsv)));
    browserConfiguration.setAllowCredentials(false);

    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/graphql", frontendConfiguration);
    source.registerCorsConfiguration("/api/browser/**", browserConfiguration);
    return new CorsFilter(source);
  }

  private List<String> parsePatterns(String csv) {
    return Arrays.stream(csv.split(","))
        .map(String::trim)
        .filter(pattern -> !pattern.isEmpty())
        .toList();
  }

  private List<String> mergePatterns(List<String> first, List<String> second) {
    return java.util.stream.Stream.concat(first.stream(), second.stream()).distinct().toList();
  }
}

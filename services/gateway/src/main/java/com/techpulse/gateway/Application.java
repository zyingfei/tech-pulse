package com.techpulse.gateway;

import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.config.ControlPlaneProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({
    ControlPlaneProperties.class,
    BrowserFacadeProperties.CorroborationProperties.class,
    BrowserFacadeProperties.LinkingProperties.class,
    BrowserFacadeProperties.TopicFitProperties.class,
    BrowserFacadeProperties.DenseRetrievalProperties.class,
    BrowserFacadeProperties.NerSidecarProperties.class,
    BrowserFacadeProperties.BridgeSurfaceProperties.class
})
public class Application {
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}

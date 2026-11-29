package com.chicagoland.commuter.live;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * API keys for live data, under {@code commuter.live.*}. Each feature turns itself off when its key is blank.
 * The keys come from environment variables (CTA_BUS_TRACKER_KEY, CTA_TRAIN_TRACKER_KEY, METRA_API_KEY)
 * so they never end up in the repository.
 */
@ConfigurationProperties("commuter.live")
public record LiveProperties(String ctaBusKey, String ctaTrainKey, String metraKey,
                             String ctaBusUrl, String ctaTrainUrl, String metraTripUpdatesUrl) {

    public boolean busEnabled() {
        return ctaBusKey != null && !ctaBusKey.isBlank();
    }

    public boolean trainEnabled() {
        return ctaTrainKey != null && !ctaTrainKey.isBlank();
    }

    public boolean metraEnabled() {
        return metraKey != null && !metraKey.isBlank();
    }
}

package com.chicagoland.commuter.streets;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings under {@code commuter.streets.*}.
 *
 * @param enabled  build the street map at startup (needs ~4 GB of memory the first time)
 * @param osmUrl   where to download the OpenStreetMap file
 * @param osmFile  where the downloaded file is kept
 * @param graphDir where the prepared street graph is stored, so later starts take seconds
 */
@ConfigurationProperties("commuter.streets")
public record StreetProperties(boolean enabled, String osmUrl, Path osmFile, Path graphDir) {
}

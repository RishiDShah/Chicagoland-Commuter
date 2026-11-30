package com.chicagoland.commuter;

import com.chicagoland.commuter.gtfs.GtfsDownloader;
import com.chicagoland.commuter.gtfs.GtfsImporter;
import com.chicagoland.commuter.gtfs.GtfsProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Imports the small sample feeds in src/test/resources/gtfs. */
public final class SampleFeeds {

    private SampleFeeds() {
    }

    public static void importAll(GtfsImporter importer, Path tmp) throws Exception {
        importer.importAll(List.of(feed("metra", "Metra", tmp), feed("cta", "CTA", tmp)));
    }

    /** Zips one sample folder the way the agencies publish it. */
    public static GtfsImporter.FeedFile feed(String id, String name, Path tmp) throws Exception {
        Path folder = Path.of("src/test/resources/gtfs", id);
        Path zip = tmp.resolve(id + ".zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zip)); Stream<Path> files = Files.list(folder)) {
            for (Path file : files.toList()) {
                out.putNextEntry(new ZipEntry(file.getFileName().toString()));
                Files.copy(file, out);
                out.closeEntry();
            }
        }
        var feed = new GtfsProperties.Feed(id, name, "https://example.test/" + id + ".zip", null, null);
        return new GtfsImporter.FeedFile(feed, zip, GtfsDownloader.sha256(zip), feed.url());
    }
}

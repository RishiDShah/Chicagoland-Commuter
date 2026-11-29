package com.chicagoland.commuter.streets;

import com.chicagoland.commuter.web.Http;
import com.graphhopper.GHRequest;
import com.graphhopper.GHResponse;
import com.graphhopper.GraphHopper;
import com.graphhopper.config.Profile;
import com.graphhopper.isochrone.algorithm.ShortestPathTree;
import com.graphhopper.routing.ev.Subnetwork;
import com.graphhopper.routing.querygraph.QueryGraph;
import com.graphhopper.routing.util.DefaultSnapFilter;
import com.graphhopper.routing.util.TraversalMode;
import com.graphhopper.routing.weighting.Weighting;
import com.graphhopper.storage.index.Snap;
import com.graphhopper.util.CustomModel;
import com.graphhopper.util.GHUtility;
import com.graphhopper.util.PMap;
import com.graphhopper.util.PointList;
import com.graphhopper.json.Statement;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Driving and biking directions on the OpenStreetMap street network, using GraphHopper.
 *
 * <p>The first start downloads the Illinois map (~330 MB) and turns it into a routing graph, which
 * takes several minutes. The graph is saved to disk, so later starts load it in seconds. Until it's
 * ready, trips that need streets fall back to transit with walking.
 */
@Service
public class StreetRouter {

    private static final Logger log = LoggerFactory.getLogger(StreetRouter.class);

    public enum Mode {
        CAR("car"), BIKE("bike");

        final String profile;

        Mode(String profile) {
            this.profile = profile;
        }
    }

    public enum State { DISABLED, LOADING, READY, FAILED }

    /** A route along streets. Points are [lat, lon] pairs. */
    public record Route(int seconds, double meters, List<double[]> points) {
    }

    /** A place we want the driving time to, e.g. a Metra station. */
    public record Target(String id, double lat, double lon) {
    }

    private final StreetProperties properties;
    private volatile GraphHopper hopper;
    private volatile State state;
    private volatile String error;

    public StreetRouter(StreetProperties properties) {
        this.properties = properties;
        this.state = properties.enabled() ? State.LOADING : State.DISABLED;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void loadInBackground() {
        if (properties.enabled()) {
            Thread.ofVirtual().name("street-map").start(this::load);
        }
    }

    /** Downloads the map if needed and builds (or reloads) the routing graph. */
    public synchronized void load() {
        if (hopper != null) {
            return;
        }
        state = State.LOADING;
        try {
            boolean graphExists = Files.exists(properties.graphDir().resolve("properties"));
            if (!graphExists && !Files.exists(properties.osmFile())) {
                log.info("Downloading the street map from {} (about 330 MB, first start only)", properties.osmUrl());
                Http.download(properties.osmUrl(), properties.osmFile(), Duration.ofMinutes(30));
            }
            long started = System.nanoTime();
            if (!graphExists) {
                log.info("Building the street graph. This takes several minutes the first time.");
            }
            GraphHopper gh = new GraphHopper();
            gh.setOSMFile(properties.osmFile().toString());
            gh.setGraphHopperLocation(properties.graphDir().toString());
            gh.setEncodedValuesString("car_access, car_average_speed, road_access, road_class, roundabout, "
                    + "bike_access, bike_average_speed, bike_priority, bike_road_access, max_speed");
            gh.setProfiles(carProfile(), bikeProfile());
            gh.importOrLoad();
            hopper = gh;
            state = State.READY;
            log.info("Street map ready in {} s", (System.nanoTime() - started) / 1_000_000_000);
        } catch (Exception | OutOfMemoryError e) {
            state = State.FAILED;
            error = e.getMessage();
            log.error("Street map failed to load; trips will use transit and walking only", e);
        }
    }

    public State state() {
        return state;
    }

    public String error() {
        return error;
    }

    public boolean ready() {
        return state == State.READY;
    }

    /** Fastest route between two points, or empty if the map isn't ready or there is no route. */
    public Optional<Route> route(double fromLat, double fromLon, double toLat, double toLon, Mode mode) {
        GraphHopper gh = hopper;
        if (gh == null) {
            return Optional.empty();
        }
        GHResponse response = gh.route(new GHRequest(fromLat, fromLon, toLat, toLon).setProfile(mode.profile));
        if (response.hasErrors()) {
            return Optional.empty();
        }
        var best = response.getBest();
        PointList pl = best.getPoints();
        List<double[]> points = new ArrayList<>(pl.size());
        for (int i = 0; i < pl.size(); i++) {
            points.add(new double[] {pl.getLat(i), pl.getLon(i)});
        }
        return Optional.of(new Route((int) Math.round(best.getTime() / 1000.0), best.getDistance(), points));
    }

    /**
     * Driving (or biking) times in seconds from one point to many targets at once, using a single search
     * that spreads out from the start. Targets farther than {@code maxSeconds} are left out.
     */
    public Map<String, Integer> timesTo(double fromLat, double fromLon, List<Target> targets, Mode mode,
                                        int maxSeconds) {
        GraphHopper gh = hopper;
        if (gh == null || targets.isEmpty()) {
            return Map.of();
        }
        Weighting weighting = gh.createWeighting(gh.getProfile(mode.profile), new PMap());
        var filter = new DefaultSnapFilter(weighting,
                gh.getEncodingManager().getBooleanEncodedValue(Subnetwork.key(mode.profile)));
        Snap start = gh.getLocationIndex().findClosest(fromLat, fromLon, filter);
        if (!start.isValid()) {
            return Map.of();
        }
        Map<Integer, List<Target>> byNode = new HashMap<>();
        for (Target t : targets) {
            Snap snap = gh.getLocationIndex().findClosest(t.lat(), t.lon(), filter);
            if (snap.isValid()) {
                byNode.computeIfAbsent(snap.getClosestNode(), k -> new ArrayList<>()).add(t);
            }
        }
        QueryGraph graph = QueryGraph.create(gh.getBaseGraph(), start);
        var tree = new ShortestPathTree(graph, graph.wrapWeighting(weighting), false, TraversalMode.NODE_BASED);
        tree.setTimeLimit(maxSeconds * 1000.0);
        Map<String, Integer> result = new HashMap<>();
        tree.search(start.getClosestNode(), label -> {
            List<Target> here = byNode.get(label.node);
            if (here != null) {
                int secs = (int) Math.round(label.time / 1000.0);
                for (Target t : here) {
                    result.merge(t.id(), secs, Math::min);
                }
            }
        });
        return result;
    }

    private static Profile carProfile() {
        CustomModel model = GHUtility.loadCustomModelFromJar("car.json");
        model.addToPriority(Statement.If("road_access == PRIVATE", Statement.Op.MULTIPLY, "0"));
        return new Profile("car").setCustomModel(model);
    }

    /** Bike profile that prefers bike paths and quiet streets over busy main roads. */
    private static Profile bikeProfile() {
        CustomModel model = new CustomModel();
        model.addToPriority(Statement.If("true", Statement.Op.MULTIPLY, "bike_priority"));
        model.addToPriority(Statement.If("!bike_access && (!backward_bike_access || roundabout)",
                Statement.Op.MULTIPLY, "0"));
        model.addToPriority(Statement.ElseIf("!bike_access && backward_bike_access", Statement.Op.MULTIPLY, "0.2"));
        model.addToPriority(Statement.If("bike_road_access == PRIVATE", Statement.Op.MULTIPLY, "0"));
        model.addToPriority(Statement.If("road_class == TRUNK || road_class == PRIMARY",
                Statement.Op.MULTIPLY, "0.5"));
        model.addToPriority(Statement.ElseIf("road_class == SECONDARY", Statement.Op.MULTIPLY, "0.8"));
        model.addToSpeed(Statement.If("true", Statement.Op.LIMIT, "bike_average_speed"));
        model.addToSpeed(Statement.If("!bike_access && backward_bike_access", Statement.Op.LIMIT, "6"));
        return new Profile("bike").setCustomModel(model);
    }
}

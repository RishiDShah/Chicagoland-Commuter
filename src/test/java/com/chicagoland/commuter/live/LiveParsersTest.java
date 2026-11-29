package com.chicagoland.commuter.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.transit.realtime.GtfsRealtime;
import java.time.LocalDateTime;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class LiveParsersTest {

    @Test
    void readsBusTrackerPredictions() {
        String json = """
                {"bustime-response":{"prd":[
                  {"tmstmp":"20261130 08:10","typ":"A","stpnm":"Canal & Jackson","stpid":"15993","vid":"8123",
                   "rt":"157","rtdir":"Southbound","des":"Taylor","prdtm":"20261130 08:24","dly":false,"prdctdn":"14"},
                  {"tmstmp":"20261130 08:10","typ":"A","stpid":"15993","vid":"8124","rt":"157","des":"Taylor",
                   "prdtm":"20261130 08:41","dly":true}
                ]}}""";

        var predictions = CtaBusTracker.parse(json);

        assertThat(predictions).hasSize(2);
        assertThat(predictions.getFirst()).isEqualTo(new Prediction("157", "15993",
                LocalDateTime.of(2026, 11, 30, 8, 24), false, "Taylor", "8123"));
        assertThat(predictions.get(1).delayed()).isTrue();
    }

    @Test
    void busTrackerErrorsGiveNoPredictions() {
        assertThat(CtaBusTracker.parse("""
                {"bustime-response": {"error": [ {"msg": "No arrival times"} ] }}""")).isEmpty();
    }

    @Test
    void readsTrainTrackerArrivals() {
        String json = """
                {"ctatt":{"tmst":"2026-11-30T08:10:21","errCd":"0","errNm":null,"eta":[
                  {"staId":"40350","stpId":"30069","staNm":"UIC-Halsted","stpDe":"Service toward Forest Park",
                   "rn":"108","rt":"Blue","destSt":"30077","destNm":"Forest Park","trDr":"5",
                   "prdt":"2026-11-30T08:10:01","arrT":"2026-11-30T08:14:01","isApp":"0","isSch":"0","isDly":"1"}
                ]}}""";

        var arrivals = CtaTrainTracker.parse(json);

        assertThat(arrivals).containsExactly(new Prediction("Blue", "30069",
                LocalDateTime.of(2026, 11, 30, 8, 14, 1), true, "Forest Park", "108"));
    }

    @Test
    void trainTrackerErrorGivesNoArrivals() {
        assertThat(CtaTrainTracker.parse("""
                {"ctatt":{"tmst":"2026-11-29T17:53:06","errCd":"101","errNm":"Invalid API key"}}""")).isEmpty();
    }

    @Test
    void readsMetraDelaysFromGtfsRealtime() throws Exception {
        var feed = GtfsRealtime.FeedMessage.newBuilder()
                .setHeader(GtfsRealtime.FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0"))
                .addEntity(GtfsRealtime.FeedEntity.newBuilder().setId("1")
                        .setTripUpdate(GtfsRealtime.TripUpdate.newBuilder()
                                .setTrip(GtfsRealtime.TripDescriptor.newBuilder().setTripId("MD-W_MW2208_V1_E"))
                                .addStopTimeUpdate(GtfsRealtime.TripUpdate.StopTimeUpdate.newBuilder()
                                        .setStopId("BARTLETT")
                                        .setArrival(GtfsRealtime.TripUpdate.StopTimeEvent.newBuilder().setDelay(240)))
                                .addStopTimeUpdate(GtfsRealtime.TripUpdate.StopTimeUpdate.newBuilder()
                                        .setStopId("CUS")
                                        .setArrival(GtfsRealtime.TripUpdate.StopTimeEvent.newBuilder().setDelay(420)))))
                .build();

        var delays = MetraRealtime.parse(feed.toByteArray());

        var trip = delays.get("MD-W_MW2208_V1_E");
        assertThat(trip.at("CUS")).isEqualTo(OptionalInt.of(420));
        assertThat(trip.at("BARTLETT")).isEqualTo(OptionalInt.of(240));
        // A stop without its own update uses the latest delay reported
        assertThat(trip.at("RIVERGROVE")).isEqualTo(OptionalInt.of(420));
    }
}

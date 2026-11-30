package com.chicagoland.commuter.predictor;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class TrainObservationCollectorTest {

    @Test
    void readsTrainPositionsIncludingARouteWithASingleTrain() {
        String json = """
                {"ctatt":{"tmst":"2026-12-01T08:10:21","errCd":"0","errNm":null,"route":[
                  {"@name":"blue","train":[
                    {"rn":"108","destSt":"30077","destNm":"Forest Park","trDr":"5","nextStaId":"40350",
                     "nextStpId":"30069","nextStaNm":"UIC-Halsted","prdt":"2026-12-01T08:10:01",
                     "arrT":"2026-12-01T08:14:01","isApp":"0","isDly":"1","lat":"41.87554","lon":"-87.64098"},
                    {"rn":"109","destNm":"O'Hare","nextStaId":"","arrT":""}
                  ]},
                  {"@name":"pink","train":
                    {"rn":"301","destNm":"54th/Cermak","nextStaId":"40170","nextStpId":"30032",
                     "arrT":"2026-12-01T08:11:30","isApp":"1","isDly":"0","lat":"41.885","lon":"-87.633"}
                  }
                ]}}""";

        var observations = TrainObservationCollector.parse(json);

        assertThat(observations).hasSize(2);   // the train with no next station is skipped
        var blue = observations.getFirst();
        assertThat(blue.route()).isEqualTo("blue");
        assertThat(blue.nextStopId()).isEqualTo("30069");
        assertThat(blue.predictedArrival()).isEqualTo(LocalDateTime.of(2026, 12, 1, 8, 14, 1));
        assertThat(blue.observedAt()).isEqualTo(LocalDateTime.of(2026, 12, 1, 8, 10, 21));
        assertThat(blue.delayed()).isTrue();
        assertThat(observations.get(1).approaching()).isTrue();
        assertThat(observations.get(1).route()).isEqualTo("pink");
    }

    @Test
    void errorAnswerGivesNothing() {
        assertThat(TrainObservationCollector.parse("""
                {"ctatt":{"tmst":"2026-11-29T18:10:32","errCd":"101","errNm":"Invalid API key."}}""")).isEmpty();
    }
}

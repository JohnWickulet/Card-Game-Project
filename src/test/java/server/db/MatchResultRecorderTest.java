package server.db;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MatchResultRecorderTest {

    @Test
    void equalRatingsProduceSymmetricSixteenPointSwing() {
        assertEquals(16, MatchResultRecorder.computeEloDelta(1000, 1000, 1.0));
        assertEquals(-16, MatchResultRecorder.computeEloDelta(1000, 1000, 0.0));
        assertEquals(0, MatchResultRecorder.computeEloDelta(1000, 1000, 0.5));
    }

    @Test
    void underdogVictoryAwardsMoreEloThanFavoriteVictory() {
        int underdogGain = MatchResultRecorder.computeEloDelta(900, 1200, 1.0);
        int favoriteGain = MatchResultRecorder.computeEloDelta(1200, 900, 1.0);
        assertTrue(underdogGain > 20, "Underdog win should gain >20 ELO, got " + underdogGain);
        assertTrue(favoriteGain > 0 && favoriteGain < 10, "Favorite win should gain <10 ELO, got " + favoriteGain);
    }
}

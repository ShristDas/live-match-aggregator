package com.fancode.aggregator.matchread.model;

import com.fasterxml.jackson.annotation.JsonProperty;

public record MatchView(String matchId, String status, Score score) {
    @JsonProperty
    public boolean scoreAvailable() {
        return score != null;
    }

    public record Score(int innings, int runs, int wickets, String overs) {}

    public record ScoreView(String status, Score score) {
        @JsonProperty
        public boolean scoreAvailable() {
            return score != null;
        }
    }
}

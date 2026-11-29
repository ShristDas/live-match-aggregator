package com.fancode.aggregator.matchread.model;

import java.util.List;

public record MatchPage(List<MatchView> items, String nextPageToken) {}

package com.fancode.aggregator.matchread.model;

import java.util.List;

public record CommentaryView(boolean commentaryAvailable, List<CommentaryItem> items, String nextPageToken) {}

package com.fancode.aggregator.matchread.model;

public record CommentaryItem(String ballId, long sequence, int revision, int innings,
                             int over, int ball, String text) {}

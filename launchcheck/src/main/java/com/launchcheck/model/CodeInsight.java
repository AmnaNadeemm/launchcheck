package com.launchcheck.model;

public record CodeInsight(
        String location,
        String issue,
        String recommendedChange
) {
}

package com.fancode.aggregator.assignment.mock;

import java.util.concurrent.Executors;

/** Runs both provider timelines against an already running aggregator. */
public final class ProviderSimulation {
    private ProviderSimulation() {}

    public static void main(String[] args) throws Exception {
        if (args.length > 2 || (args.length > 0 && args[0].startsWith("--"))) {
            throw new IllegalArgumentException("Usage: ProviderSimulation [provider-a-scenario] [provider-b-scenario]");
        }
        String providerAScenario = args.length == 0 ? "full-timeline" : args[0];
        String providerBScenario = args.length < 2 ? "full-timeline" : args[1];
        try (var providerB = new ProviderBMock(8082, providerBScenario);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            System.out.printf("Provider A scenario: %s, Provider B scenario: %s%n", providerAScenario, providerBScenario);
            var playback = executor.submit(() -> {
                providerB.playTimeline(true);
                return null;
            });
            try {
                ProviderAMock.main(new String[]{providerAScenario});
                playback.get();
            } finally {
                playback.cancel(true);
            }
        }
        System.out.println("Both provider timelines finished.");
    }
}

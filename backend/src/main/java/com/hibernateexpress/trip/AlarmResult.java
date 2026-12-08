package com.hibernateexpress.trip;

/**
 * One alarm on a real ride, measured afterwards: how far from the stop (or how long before
 * reaching it) it really rang, against the rider's setting. Nothing in it says who, where or when.
 *
 * @param mode road or rail
 * @param rule distance, time or arrival
 * @param target the setting: metres for distance and arrival, seconds for time
 * @param error the true value minus the setting, in the same unit: positive rang early, negative late
 * @param gpsGapSec seconds between the GPS fixes the true value was worked out from
 * @param accuracyM the GPS accuracy the phone reported around the ring, in metres
 */
public record AlarmResult(String mode, String rule, double target, double error, double gpsGapSec, double accuracyM) {}

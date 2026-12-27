package com.tomato;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Distances, route planning and ETA. Pure functions. */
final class Geo {
    static final double SPEED_MPS = 5.5;   // about 20 km/h
    static final double ROAD_FACTOR = 1.3; // straight line to road distance
    static final int STOP_SECONDS = 60;

    record Point(double lat, double lng) {
    }

    record Job(String orderId, boolean pickedUp, Point restaurant, Point drop) {
    }

    record Stop(String type, String orderId, Point at) {
    }

    static double metres(Point a, Point b) {
        double lat1 = Math.toRadians(a.lat()), lat2 = Math.toRadians(b.lat());
        double dLat = lat2 - lat1, dLng = Math.toRadians(b.lng() - a.lng());
        double h = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(lat1) * Math.cos(lat2) * Math.pow(Math.sin(dLng / 2), 2);
        return 12_742_000 * Math.asin(Math.sqrt(h));
    }

    static double travelSeconds(Point a, Point b) {
        return metres(a, b) * ROAD_FACTOR / SPEED_MPS;
    }

    /** Greedy nearest next stop. A drop becomes eligible only after its pickup. */
    static List<Stop> route(Point start, List<Job> jobs) {
        var open = new ArrayList<Stop>();
        for (Job j : jobs) {
            open.add(j.pickedUp() ? new Stop("drop", j.orderId(), j.drop())
                    : new Stop("pickup", j.orderId(), j.restaurant()));
        }
        var done = new ArrayList<Stop>();
        Point here = start;
        while (!open.isEmpty()) {
            Point from = here;
            Stop next = open.stream().min(Comparator.comparingDouble(s -> metres(from, s.at()))).orElseThrow();
            open.remove(next);
            done.add(next);
            here = next.at();
            if (next.type().equals("pickup")) {
                jobs.stream().filter(j -> j.orderId().equals(next.orderId())).findFirst()
                        .ifPresent(j -> open.add(new Stop("drop", j.orderId(), j.drop())));
            }
        }
        return done;
    }

    static int etaSeconds(Point start, List<Stop> stops, String orderId) {
        double total = 0;
        Point here = start;
        for (Stop s : stops) {
            total += travelSeconds(here, s.at()) + STOP_SECONDS;
            here = s.at();
            if (s.orderId().equals(orderId) && s.type().equals("drop")) {
                break;
            }
        }
        return (int) total;
    }
}

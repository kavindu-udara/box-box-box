import java.io.*;
import java.util.*;

/**
 * Box Box Box - F1 Race Simulator
 *
 * Reads a race configuration JSON from stdin and writes a finishing-positions
 * JSON to stdout. The lap-time model uses:
 *
 *   lap_time = base_lap_time + compound_delta[tire]
 *              + degrade_rate[tire] * (tire_age - 1)
 *
 * where tire_age increments by 1 at the start of every lap (first lap = age 1).
 * Pit-stop penalty (pit_lane_time) is added to total time when a driver pits.
 * Drivers with equal total time are ordered by starting-grid position.
 */
public class RaceSimulator {

    // ---------------------------------------------------------------------------
    // Tire model constants
    // ---------------------------------------------------------------------------

    private static final Map<String, Double> COMPOUND_DELTA = new HashMap<>();
    private static final Map<String, Double> DEGRADE_RATE   = new HashMap<>();

    static {
        COMPOUND_DELTA.put("SOFT",   -2.0);
        COMPOUND_DELTA.put("MEDIUM",  0.0);
        COMPOUND_DELTA.put("HARD",    1.5);

        DEGRADE_RATE.put("SOFT",   0.091875);
        DEGRADE_RATE.put("MEDIUM", 0.02);
        DEGRADE_RATE.put("HARD",   0.0085);
    }

    // ---------------------------------------------------------------------------
    // Main
    // ---------------------------------------------------------------------------

    public static void main(String[] args) throws IOException {
        // Read all stdin
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            sb.append(line).append('\n');
        }
        String json = sb.toString();

        // Parse the JSON
        String raceId = extractString(json, "race_id");

        // race_config fields
        double baseLapTime = extractDouble(json, "base_lap_time");
        double pitLaneTime = extractDouble(json, "pit_lane_time");
        int totalLaps      = (int) extractDouble(json, "total_laps");

        // Parse strategies for pos1..pos20
        List<DriverResult> results = new ArrayList<>();

        for (int pos = 1; pos <= 20; pos++) {
            String posKey = "\"pos" + pos + "\"";
            int posStart = json.indexOf(posKey);
            if (posStart < 0) continue;

            // Find the opening brace of the strategy object
            int braceOpen = json.indexOf('{', posStart + posKey.length());
            if (braceOpen < 0) continue;
            int braceClose = findMatchingBrace(json, braceOpen);
            String stratJson = json.substring(braceOpen, braceClose + 1);

            String driverId    = extractString(stratJson, "driver_id");
            String startingTire = extractString(stratJson, "starting_tire");

            // Parse pit stops array
            Map<Integer, String> pitSchedule = parsePitStops(stratJson);

            // Simulate this driver's race
            double totalTime = simulateDriver(baseLapTime, pitLaneTime, totalLaps,
                                              startingTire, pitSchedule);

            results.add(new DriverResult(driverId, totalTime, pos));
        }

        // Sort: fastest time first, grid position as tiebreaker
        results.sort(Comparator.comparingDouble(DriverResult::totalTime)
                               .thenComparingInt(DriverResult::gridPos));

        // Build output JSON
        StringBuilder out = new StringBuilder();
        out.append("{\"race_id\":\"").append(raceId).append("\",\"finishing_positions\":[");
        for (int i = 0; i < results.size(); i++) {
            if (i > 0) out.append(',');
            out.append('"').append(results.get(i).driverId).append('"');
        }
        out.append("]}");

        System.out.println(out);
    }

    // ---------------------------------------------------------------------------
    // Race simulation for one driver
    // ---------------------------------------------------------------------------

    private static double simulateDriver(double baseLapTime, double pitLaneTime,
                                         int totalLaps, String startingTire,
                                         Map<Integer, String> pitSchedule) {
        String currentTire = startingTire;
        int tireAge        = 0;
        double totalTime   = 0.0;

        for (int lap = 1; lap <= totalLaps; lap++) {
            tireAge++; // tire age increments to 1 on the first lap of a fresh set

            double lapTime = baseLapTime
                    + COMPOUND_DELTA.get(currentTire)
                    + DEGRADE_RATE.get(currentTire) * (tireAge - 1);
            totalTime += lapTime;

            // Pit at the end of this lap
            if (pitSchedule.containsKey(lap)) {
                totalTime  += pitLaneTime;
                currentTire = pitSchedule.get(lap);
                tireAge     = 0;
            }
        }
        return totalTime;
    }

    // ---------------------------------------------------------------------------
    // Simple JSON helpers (no external dependencies)
    // ---------------------------------------------------------------------------

    /** Extracts the value of the FIRST occurrence of {@code "key": <value>}. */
    private static String extractString(String json, String key) {
        String search = "\"" + key + "\"";
        int idx = json.indexOf(search);
        if (idx < 0) return "";
        int colon = json.indexOf(':', idx + search.length());
        if (colon < 0) return "";
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) return "";
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) return "";
        return json.substring(q1 + 1, q2);
    }

    /** Extracts the numeric value of the FIRST occurrence of {@code "key": <number>}. */
    private static double extractDouble(String json, String key) {
        String search = "\"" + key + "\"";
        int idx = json.indexOf(search);
        if (idx < 0) return 0.0;
        int colon = json.indexOf(':', idx + search.length());
        if (colon < 0) return 0.0;
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) start++;
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end))
                || json.charAt(end) == '.' || json.charAt(end) == '-')) end++;
        if (start >= end) return 0.0;
        return Double.parseDouble(json.substring(start, end));
    }

    /**
     * Parses the {@code pit_stops} array inside a strategy JSON fragment.
     * Returns a map from lap number to the new tire compound.
     */
    private static Map<Integer, String> parsePitStops(String stratJson) {
        Map<Integer, String> schedule = new HashMap<>();
        int arrayStart = stratJson.indexOf("\"pit_stops\"");
        if (arrayStart < 0) return schedule;
        int bracketOpen = stratJson.indexOf('[', arrayStart);
        if (bracketOpen < 0) return schedule;
        int bracketClose = stratJson.indexOf(']', bracketOpen);
        if (bracketClose < 0) return schedule;
        String arrJson = stratJson.substring(bracketOpen, bracketClose + 1);

        // Each pit stop is an object { "lap": N, "from_tire": "...", "to_tire": "..." }
        int pos = 0;
        while (pos < arrJson.length()) {
            int objStart = arrJson.indexOf('{', pos);
            if (objStart < 0) break;
            int objEnd = findMatchingBrace(arrJson, objStart);
            if (objEnd < 0) break;
            String obj = arrJson.substring(objStart, objEnd + 1);

            int lap     = (int) extractDouble(obj, "lap");
            String tire = extractString(obj, "to_tire");
            if (lap > 0 && !tire.isEmpty()) {
                schedule.put(lap, tire);
            }
            pos = objEnd + 1;
        }
        return schedule;
    }

    /**
     * Finds the index of the closing brace {@code '}'} that matches the opening
     * brace at {@code start}.
     */
    private static int findMatchingBrace(String s, int start) {
        int depth = 0;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    // ---------------------------------------------------------------------------
    // Driver result record
    // ---------------------------------------------------------------------------

    private static class DriverResult {
        final String driverId;
        final double totalTime;
        final int gridPos;

        DriverResult(String driverId, double totalTime, int gridPos) {
            this.driverId  = driverId;
            this.totalTime = totalTime;
            this.gridPos   = gridPos;
        }

        double totalTime() { return totalTime; }
        int gridPos()      { return gridPos; }
    }
}

package org.texboobcat.wcpu.region;

import java.util.ArrayList;
import java.util.List;

// The tick rates a region can be given. Kept apart from RegionThrottle so that the client JAR can
// list them without any server code.
public final class RungLadder {

    static final int[] KEEP = {1, 3, 1, 1, 1, 1, 1, 1, 1, 1};
    static final int[] DIVISOR = {1, 4, 2, 3, 4, 5, 8, 10, 16, 20};

    private RungLadder() {
    }

    // "1/1" is full speed, then 3/4, 1/2 ... 1/20.
    public static List<String> labels() {
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < DIVISOR.length; i++) {
            labels.add(KEEP[i] + "/" + DIVISOR[i]);
        }
        return labels;
    }
}

package org.texboobcat.wcpu.client;

// Colours of the region monitor. Dark grey layers rather than black, with text contrast above 4.5:1.
final class MonitorStyle {

    static final int BACKGROUND = 0xFF121417;
    static final int PANEL = 0xFF1B1F24;
    static final int RAISED = 0xFF252A31;
    static final int HOVER = 0xFF2E343D;
    static final int BORDER = 0xFF333A43;
    static final int ACCENT = 0xFF5AA9FF;
    static final int TEXT = 0xFFE8EAED;
    static final int MUTED = 0xFFA3ABB5;

    // Upper bounds in milliseconds of every load level but the last.
    static final float[] LIMITS = {2, 5, 10, 20};
    static final int[] HEAT = {0xFF3DD68C, 0xFFB5D33D, 0xFFFFC53D, 0xFFFF8B3D, 0xFFFF5C6C};
    static final String[] HEAT_LABELS = {"<2", "2-5", "5-10", "10-20", "20+"};

    private MonitorStyle() {
    }

    static int heat(float millis) {
        int level = 0;
        while (level < LIMITS.length && millis >= LIMITS[level]) {
            level++;
        }
        return HEAT[level];
    }
}

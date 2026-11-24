package org.local.attendancebridge;

final class DepartureConditions {
    static boolean ready(String mode, boolean lidClosed, boolean outside) {
        switch (mode) {
            case "lid": return lidClosed;
            case "place": return outside;
            case "any": return lidClosed || outside;
            case "all": return lidClosed && outside;
            default: return false;
        }
    }
}

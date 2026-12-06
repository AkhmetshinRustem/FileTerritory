package org.fileterritory.android;

final class PlaybackTime {
    static int parseMillis(String value, int duration) {
        String[] fields = value.trim().split(":", -1);
        if (fields.length > 3 || duration < 0) return -1;
        try {
            long seconds = 0;
            for (int i = 0; i < fields.length; i++) {
                String field = fields[i];
                if (field.isEmpty() || !field.chars().allMatch(Character::isDigit)) return -1;
                long segment = Long.parseLong(field);
                if (i > 0 && segment > 59) return -1;
                seconds = Math.addExact(Math.multiplyExact(seconds, 60), segment);
            }
            long milliseconds = Math.multiplyExact(seconds, 1000);
            return milliseconds <= duration ? (int) milliseconds : -1;
        } catch (NumberFormatException | ArithmeticException invalid) {
            return -1;
        }
    }

    private PlaybackTime() {}
}

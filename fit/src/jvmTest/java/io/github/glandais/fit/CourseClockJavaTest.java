package io.github.glandais.fit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import io.github.glandais.elevation.MathConstants;
import io.github.glandais.engine.path.Path;
import org.junit.Test;

/** Java callability of {@code withCourseClock}, in Java on purpose (see FitJavaInteropTest). */
public class CourseClockJavaTest {

    private static Path route(double timeMs) {
        Path p = new Path(4);
        for (int i = 0; i < 4; i++) {
            p.setLatitude(i, (45.0 + i * 0.001) * MathConstants.DEG_TO_RAD);
            p.setLongitude(i, 6.0 * MathConstants.DEG_TO_RAD);
            p.setElevation(i, 100.0 + i);
            p.setTime(i, timeMs * i);
        }
        p.computeDerivedData();
        return p;
    }

    @Test
    public void shortFormGivesAClockAtTwentyFiveKmh() {
        Path route = route(0.0);
        assertFalse(CourseClockJvm.hasUsableClock(route));

        Path clocked = CourseClockJvm.withCourseClock(route);

        assertTrue(CourseClockJvm.hasUsableClock(clocked));
        assertEquals(clocked.time(3), CourseClockJvm.withCourseClock(route, 25 / 3.6).time(3), 0.0);
    }

    @Test
    public void onlyAMissingClockIsFilledIn() {
        Path route = route(0.0);
        Path recorded = route(10_000.0);

        assertTrue(CourseClockJvm.isClockless(route));
        assertTrue(CourseClockJvm.hasUsableClock(CourseClockJvm.withCourseClockIfMissing(route)));
        assertSame(recorded, CourseClockJvm.withCourseClockIfMissing(recorded));
    }

    @Test
    public void aPathWithAClockComesBackUnchanged() {
        Path recorded = route(10_000.0);

        assertSame(recorded, CourseClockJvm.withCourseClock(recorded));
    }
}

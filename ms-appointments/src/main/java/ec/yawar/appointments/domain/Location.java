package ec.yawar.appointments.domain;

/** Geographic position of a point (not personal data: it is the place of the point, not of a donor). */
public record Location(double lat, double lon) {

    public Location {
        if (Double.isNaN(lat) || lat < -90 || lat > 90) {
            throw new IllegalArgumentException("latitude must be between -90 and 90");
        }
        if (Double.isNaN(lon) || lon < -180 || lon > 180) {
            throw new IllegalArgumentException("longitude must be between -180 and 180");
        }
    }
}

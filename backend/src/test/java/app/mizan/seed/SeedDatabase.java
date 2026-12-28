package app.mizan.seed;

import org.springframework.jdbc.core.simple.JdbcClient;

/** The seed container's owner and cloner connections for the seed tests in other packages. */
public final class SeedDatabase {

    private SeedDatabase() {
    }

    public static JdbcClient owner() {
        return SeedTestcontainers.owner();
    }

    /** Of the detector evaluation's own container. */
    public static JdbcClient detectorOwner() {
        return SeedTestcontainers.detectorOwner();
    }

    public static JdbcClient cloner() {
        return SeedTestcontainers.cloner();
    }
}

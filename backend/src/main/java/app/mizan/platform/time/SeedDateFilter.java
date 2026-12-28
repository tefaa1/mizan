package app.mizan.platform.time;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.HexFormat;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The seed builder's dated requests (r2a 9.4, integrator decision D-S1 in docs/spec/r2-contracts-notes.md): the seed
 * builder drives the R2 history through the real HTTP API on the app's own port, and a request carrying
 * {@value #HEADER}{@code : <date> <token>} runs under {@link SeedClock#at} with that business date. The token is random
 * per process and only handed to in-process callers ({@link #token()}), so no outside client can move a business date;
 * a request with a wrong token is served without the override.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SeedDateFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Mizan-Seed-Date";

    private static final String TOKEN = newToken();

    private static String newToken() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /** The per-process token an in-process seed client sends after the date. */
    public static String token() {
        return TOKEN;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HEADER);
        LocalDate date = null;
        if (header != null) {
            String[] parts = header.strip().split("\\s+");
            if (parts.length == 2 && TOKEN.equals(parts[1])) {
                date = LocalDate.parse(parts[0]);
            }
        }
        if (date == null) {
            chain.doFilter(request, response);
            return;
        }
        try {
            SeedClock.at(date, () -> {
                try {
                    chain.doFilter(request, response);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                } catch (ServletException e) {
                    throw new IllegalStateException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }
}
